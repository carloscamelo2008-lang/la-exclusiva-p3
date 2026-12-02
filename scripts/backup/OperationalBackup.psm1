Set-StrictMode -Version 2.0

$script:BackupNativeCommandOverride = $null
$script:PgImage = 'postgres:18-bookworm@sha256:194e55feb2597b1465dbee81cc9fd8d204566cd2eb42c8d22fd6c931a38781b1'

function Set-BackupNativeCommandOverride {
    param([scriptblock]$CommandRunner)
    $script:BackupNativeCommandOverride = $CommandRunner
}

function ConvertTo-BackupRelativePath {
    param([Parameter(Mandatory)][string]$BaseDirectory, [Parameter(Mandatory)][string]$RelativePath)
    if ([string]::IsNullOrWhiteSpace($RelativePath) -or $RelativePath.Contains('\') -or $RelativePath.Contains(':') -or $RelativePath.StartsWith('/') -or $RelativePath -match '[\x00-\x1f]') {
        throw 'El manifiesto contiene una ruta no permitida.'
    }
    $segments = $RelativePath.Split('/')
    foreach ($segment in $segments) {
        if ($segment -in @('', '.', '..')) { throw 'El manifiesto contiene una ruta no permitida.' }
    }
    $native = $RelativePath.Replace('/', [System.IO.Path]::DirectorySeparatorChar)
    $base = [System.IO.Path]::GetFullPath($BaseDirectory)
    $full = [System.IO.Path]::GetFullPath((Join-Path $base $native))
    if (-not (Test-BackupPathWithin -Path $full -Root $base)) { throw 'La ruta del manifiesto sale del paquete de respaldo.' }
    return $full
}

function New-BackupVerificationResult {
    param([string]$Status, [string]$Summary, [object[]]$Issues = @(), [object]$Manifest = $null)
    return [pscustomobject]@{ Status = $Status; Summary = $Summary; Issues = @($Issues); Manifest = $Manifest }
}

function Get-BackupManifestFileMap {
    param([Parameter(Mandatory)]$Manifest)
    $map = @{}
    foreach ($entry in $Manifest.files) { $map[[string]$entry.path] = $entry }
    return $map
}

function Test-LaExclusivaBackupBundle {
    [CmdletBinding()]
    param([Parameter(Mandatory)][string]$BackupPath, [string]$PgRestorePath, [switch]$SkipArchiveInspection)
    $root = [System.IO.Path]::GetFullPath($BackupPath)
    if (-not (Test-Path -LiteralPath $root -PathType Container)) {
        return New-BackupVerificationResult 'INCOMPLETO' 'No existe la carpeta del paquete.' @('Falta la carpeta de respaldo.')
    }
    try { Assert-BackupNoReparsePoint -Path $root }
    catch { return New-BackupVerificationResult 'CORRUPTO' 'El paquete contiene una ruta enlazada no permitida.' @('Enlace o punto de reanálisis.') }
    $manifestPath = Join-Path $root 'manifest.json'
    if (-not (Test-Path -LiteralPath $manifestPath -PathType Leaf)) {
        return New-BackupVerificationResult 'INCOMPLETO' 'Falta el manifiesto final.' @('Falta manifest.json.')
    }
    if ((Get-Item -LiteralPath $manifestPath).Length -gt 2MB) {
        return New-BackupVerificationResult 'CORRUPTO' 'El manifiesto excede el tamaño permitido.' @('Manifiesto demasiado grande.')
    }
    try { $manifest = Get-Content -LiteralPath $manifestPath -Raw -ErrorAction Stop | ConvertFrom-Json -ErrorAction Stop }
    catch { return New-BackupVerificationResult 'CORRUPTO' 'El manifiesto no es JSON válido.' @('Manifiesto malformado.') }
    if ($manifest.format -ne 'LaExclusivaBackup' -or [int]$manifest.manifestVersion -ne 1 -or
        [string]::IsNullOrWhiteSpace([string]$manifest.backupId) -or $null -eq $manifest.database -or
        $null -eq $manifest.files -or $manifest.files.Count -lt 1) {
        return New-BackupVerificationResult 'CORRUPTO' 'La estructura del manifiesto no cumple el formato.' @('Estructura o versión de manifiesto inválida.') $manifest
    }
    if ($manifest.schemaVersions -notcontains 'V116') {
        return New-BackupVerificationResult 'INCOMPLETO' 'El paquete no declara el esquema requerido V116.' @('Falta V116 en el manifiesto.') $manifest
    }
    if ($manifest.database.contentFingerprintAlgorithm -cne 'pg-hashtextextended-xor-sum-v1' -or
        $null -eq $manifest.tableRowCounts -or $manifest.tableRowCounts.Count -lt 1) {
        return New-BackupVerificationResult 'CORRUPTO' 'Falta la huella de contenido de las tablas.' @('El manifiesto no identifica huellas de filas verificables.') $manifest
    }
    $seenTables = @{}
    foreach ($tableEntry in $manifest.tableRowCounts) {
        if ([string]$tableEntry.table -notmatch '^public\.[A-Za-z_][A-Za-z0-9_$]*$' -or
            [long]$tableEntry.rows -lt 0 -or [string]$tableEntry.contentFingerprint -notmatch '^-?\d+\|-?\d+$' -or
            $seenTables.ContainsKey([string]$tableEntry.table)) {
            return New-BackupVerificationResult 'CORRUPTO' 'Una huella de tabla en el manifiesto no es válida.' @('Registro de filas o huella de contenido inválido.') $manifest
        }
        $seenTables[[string]$tableEntry.table] = $true
    }
    if ([string]::IsNullOrWhiteSpace([string]$manifest.database.name) -or
        [string]::IsNullOrWhiteSpace([string]$manifest.database.host) -or
        [int]$manifest.database.port -lt 1 -or [int]$manifest.database.port -gt 65535) {
        return New-BackupVerificationResult 'CORRUPTO' 'El manifiesto no identifica con precisión la base respaldada.' @('Metadatos de destino inválidos.') $manifest
    }
    $seen = @{}
    $expected = @{}
    $databaseCount = 0
    foreach ($entry in $manifest.files) {
        if ($null -eq $entry.path -or $entry.kind -notin @('postgres-custom','product-image','report') -or
            [long]$entry.sizeBytes -lt 1 -or $entry.sha256 -notmatch '^[0-9a-f]{64}$') {
            return New-BackupVerificationResult 'CORRUPTO' 'El manifiesto contiene un registro de archivo inválido.' @('Registro de archivo inválido.') $manifest
        }
        $relative = [string]$entry.path
        if ($seen.ContainsKey($relative)) { return New-BackupVerificationResult 'CORRUPTO' 'El manifiesto contiene rutas duplicadas.' @('Ruta duplicada.') $manifest }
        $seen[$relative] = $true
        try { $full = ConvertTo-BackupRelativePath -BaseDirectory $root -RelativePath $relative }
        catch { return New-BackupVerificationResult 'CORRUPTO' 'El manifiesto contiene una ruta peligrosa.' @('Ruta relativa peligrosa.') $manifest }
        if (-not (Test-Path -LiteralPath $full -PathType Leaf)) {
            return New-BackupVerificationResult 'INCOMPLETO' 'Falta un archivo declarado en el manifiesto.' @("Falta: $relative") $manifest
        }
        try { Assert-BackupNoReparsePoint -Path $full }
        catch { return New-BackupVerificationResult 'CORRUPTO' 'Un archivo del paquete es un enlace.' @("Enlace: $relative") $manifest }
        $actual = Get-Item -LiteralPath $full -Force
        if ([long]$actual.Length -ne [long]$entry.sizeBytes) {
            return New-BackupVerificationResult 'CORRUPTO' 'El tamaño de un archivo no coincide.' @("Tamaño distinto: $relative") $manifest
        }
        if ((Get-BackupSha256 -Path $full) -cne [string]$entry.sha256) {
            return New-BackupVerificationResult 'CORRUPTO' 'El SHA-256 de un archivo no coincide.' @("Hash distinto: $relative") $manifest
        }
        if ($entry.kind -eq 'postgres-custom') {
            if ($relative -cne 'database.dump') { return New-BackupVerificationResult 'CORRUPTO' 'El volcado PostgreSQL tiene una ruta inesperada.' @('Ruta del volcado no válida.') $manifest }
            $databaseCount++
        } elseif ($entry.kind -eq 'product-image') {
            if (-not $relative.StartsWith('product-images/') -or [System.IO.Path]::GetFileName($relative) -notmatch '^[0-9a-f]{64}\.(png|jpg)$') {
                return New-BackupVerificationResult 'CORRUPTO' 'Una fotografía está fuera de su carpeta o tiene nombre inválido.' @('Ruta de fotografía inválida.') $manifest
            }
            try {
                Assert-BackupProductImage -Path $full
                if ((Get-BackupSha256 -Path $full) -cne [System.IO.Path]::GetFileNameWithoutExtension($relative)) {
                    return New-BackupVerificationResult 'CORRUPTO' 'El nombre de una fotografía no coincide con su SHA-256.' @('Fotografía content-addressed inválida.') $manifest
                }
            } catch {
                return New-BackupVerificationResult 'CORRUPTO' 'Una fotografía no cumple el formato local permitido.' @('Fotografía vacía, demasiado grande o con firma inválida.') $manifest
            }
        } elseif ($entry.kind -eq 'report') {
            if (-not $relative.StartsWith('reports/') -or [System.IO.Path]::GetExtension($relative) -notmatch '^\.[pP][dD][fF]$') {
                return New-BackupVerificationResult 'CORRUPTO' 'Un PDF está fuera de su carpeta o tiene extensión inválida.' @('Ruta de reporte inválida.') $manifest
            }
        }
        $expected[$relative] = $true
    }
    if ($databaseCount -ne 1) { return New-BackupVerificationResult 'INCOMPLETO' 'Debe existir un solo volcado PostgreSQL.' @('Volcado PostgreSQL faltante o duplicado.') $manifest }
    $pending = New-Object 'System.Collections.Generic.Stack[string]'
    $pending.Push($root)
    while ($pending.Count -gt 0) {
        $dir = $pending.Pop()
        try { $children = @(Get-ChildItem -LiteralPath $dir -Force -ErrorAction Stop) }
        catch { return New-BackupVerificationResult 'ERROR_CONFIGURACION' 'No se pudo leer por completo la carpeta del paquete.' @('Acceso de lectura insuficiente.') $manifest }
        foreach ($item in $children) {
            if (($item.Attributes -band [System.IO.FileAttributes]::ReparsePoint) -ne 0) {
                return New-BackupVerificationResult 'CORRUPTO' 'El paquete contiene enlaces no permitidos.' @('Enlace o punto de reanálisis.') $manifest
            }
            if ($item.PSIsContainer) { $pending.Push($item.FullName); continue }
            $relative = $item.FullName.Substring($root.TrimEnd([System.IO.Path]::DirectorySeparatorChar, [System.IO.Path]::AltDirectorySeparatorChar).Length).TrimStart([System.IO.Path]::DirectorySeparatorChar, [System.IO.Path]::AltDirectorySeparatorChar).Replace([System.IO.Path]::DirectorySeparatorChar, '/').Replace([System.IO.Path]::AltDirectorySeparatorChar, '/')
            if ($relative -cne 'manifest.json' -and -not $expected.ContainsKey($relative)) {
                return New-BackupVerificationResult 'CORRUPTO' 'El paquete contiene un archivo no declarado.' @("Archivo no declarado: $relative") $manifest
            }
        }
    }
    if (-not $SkipArchiveInspection) {
        try { $tool = Resolve-BackupTool -Name 'pg_restore' -Path $PgRestorePath }
        catch { return New-BackupVerificationResult 'ERROR_CONFIGURACION' 'No está disponible pg_restore.' @('Falta la utilidad pg_restore.') $manifest }
        try {
            $archiveList = Invoke-BackupCheckedCommand -FilePath $tool -ArgumentList @('--list', (Join-Path $root 'database.dump')) -Operation 'Inspección del archivo custom'
            if ([string]::IsNullOrWhiteSpace($archiveList)) { return New-BackupVerificationResult 'CORRUPTO' 'pg_restore no encontró entradas en el volcado.' @('Archivo PostgreSQL inválido o vacío.') $manifest }
        } catch { return New-BackupVerificationResult 'CORRUPTO' 'pg_restore rechazó el volcado PostgreSQL.' @('El volcado PostgreSQL no se puede inspeccionar.') $manifest }
    }
    return New-BackupVerificationResult 'VALIDO' ('Paquete íntegro: {0} archivos; esquema V116.' -f $expected.Count) @() $manifest
}

function Get-LaExclusivaOperationalReadiness {
    [CmdletBinding()]
    param(
        [string]$BackupPath,
        [switch]$InspectDatabase,
        [string]$ConfirmDatabaseName,
        [string]$PsqlPath,
        [string]$PgRestorePath,
        [System.Collections.IDictionary]$Environment = [System.Environment]::GetEnvironmentVariables(),
        [string]$ImagesDirectory,
        [string]$ReportsDirectory
    )
    $items = New-Object 'System.Collections.Generic.List[object]'
    $java = Get-Command java -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($null -eq $java) {
        $items.Add([pscustomobject]@{ requisito = 'Java 17'; estado = 'INCUMPLIDO'; detalle = 'No se encontró Java.' })
    } else {
        $javaResult = Invoke-BackupNativeCommand -FilePath $java.Source -ArgumentList @('-version')
        if ($javaResult.Output -match 'version "17(?:\.|"|\+)') {
            $items.Add([pscustomobject]@{ requisito = 'Java 17'; estado = 'COMPROBADO'; detalle = 'Java 17 disponible.' })
        } else {
            $items.Add([pscustomobject]@{ requisito = 'Java 17'; estado = 'INCUMPLIDO'; detalle = 'La versión disponible no es Java 17.' })
        }
    }
    $psVersion = $PSVersionTable.PSVersion
    $psState = if ($psVersion.Major -ge 5) { 'COMPROBADO' } else { 'INCUMPLIDO' }
    $items.Add([pscustomobject]@{ requisito = 'PowerShell'; estado = $psState; detalle = ('PowerShell {0}; mínimo 5.1.' -f $psVersion) })
    foreach ($toolName in @('psql','pg_dump','pg_restore')) {
        $resolved = Get-Command $toolName -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
        $status = if ($null -eq $resolved) { 'INCUMPLIDO' } else { 'COMPROBADO' }
        $detail = if ($null -eq $resolved) { 'Herramienta no disponible en PATH.' } else { 'Herramienta disponible en PATH.' }
        $items.Add([pscustomobject]@{ requisito = $toolName; estado = $status; detalle = $detail })
    }
    $dbUrl = [string]$Environment['LAEXCLUSIVA_DB_URL']
    $dbUser = [string]$Environment['LAEXCLUSIVA_DB_USER']
    $dbPassword = [string]$Environment['LAEXCLUSIVA_DB_PASSWORD']
    $persistenceMode = [string]$Environment['LAEXCLUSIVA_PERSISTENCE_MODE']
    if ([string]::IsNullOrWhiteSpace($persistenceMode)) { $persistenceMode = 'postgres' }
    $urlMatch = [regex]::Match($dbUrl, '^jdbc:postgresql://(localhost|127\.0\.0\.1)(?::([0-9]{1,5}))?/([A-Za-z0-9_][A-Za-z0-9_.-]{0,62})$')
    $portValid = -not $urlMatch.Groups[2].Success -or ([int]$urlMatch.Groups[2].Value -ge 1 -and [int]$urlMatch.Groups[2].Value -le 65535)
    if (-not $urlMatch.Success -or -not $portValid -or $persistenceMode -cne 'postgres' -or
        [string]::IsNullOrWhiteSpace($dbUser) -or [string]::IsNullOrWhiteSpace($dbPassword) -or $urlMatch.Groups[3].Value -eq 'la_exclusiva_test') {
        $items.Add([pscustomobject]@{ requisito = 'Configuración PostgreSQL'; estado = 'INCUMPLIDO'; detalle = 'Se requiere modo postgres, URL local comercial válida, puerto permitido, usuario y secreto; no se muestran valores.' })
    } else {
        $configuredPort = if ($urlMatch.Groups[2].Success) { $urlMatch.Groups[2].Value } else { '5432' }
        $items.Add([pscustomobject]@{ requisito = 'Configuración PostgreSQL'; estado = 'COMPROBADO'; detalle = ('Destino local configurado en puerto {0}; URL y credenciales ocultas.' -f $configuredPort) })
    }
    if ([string]::IsNullOrWhiteSpace($ImagesDirectory)) {
        $ImagesDirectory = if (-not [string]::IsNullOrWhiteSpace([string]$Environment['LAEXCLUSIVA_PRODUCT_IMAGES_DIR'])) { [string]$Environment['LAEXCLUSIVA_PRODUCT_IMAGES_DIR'] } else { Join-Path $HOME 'La Exclusiva\Productos' }
    }
    if ([string]::IsNullOrWhiteSpace($ReportsDirectory)) {
        $ReportsDirectory = if (-not [string]::IsNullOrWhiteSpace([string]$Environment['LAEXCLUSIVA_REPORTS_DIR'])) { [string]$Environment['LAEXCLUSIVA_REPORTS_DIR'] } else { Join-Path $HOME 'La Exclusiva\Reportes' }
    }
    foreach ($entry in @(@('Fotografías', $ImagesDirectory), @('Reportes PDF', $ReportsDirectory))) {
        try {
            $path = [System.IO.Path]::GetFullPath([string]$entry[1])
            if (-not (Test-Path -LiteralPath $path -PathType Container)) {
                $items.Add([pscustomobject]@{ requisito = $entry[0]; estado = 'INCUMPLIDO'; detalle = 'La carpeta configurada no existe o no se puede leer.' })
            } else {
                Assert-BackupNoReparsePoint -Path $path
                $acl = Get-Acl -LiteralPath $path -ErrorAction Stop
                $items.Add([pscustomobject]@{ requisito = $entry[0]; estado = 'COMPROBADO'; detalle = 'Carpeta legible; identidad ACL omitida.' })
                $items.Add([pscustomobject]@{ requisito = ('Permisos efectivos: ' + $entry[0]); estado = 'PENDIENTE'; detalle = 'Revise lectura y escritura efectiva del usuario operativo en la ACL.' })
            }
        } catch {
            $items.Add([pscustomobject]@{ requisito = $entry[0]; estado = 'INCUMPLIDO'; detalle = 'No se pudo inspeccionar la carpeta o contiene un enlace.' })
        }
    }
    if ($InspectDatabase) {
        if (-not $urlMatch.Success -or -not $portValid -or $persistenceMode -cne 'postgres' -or
            [string]::IsNullOrWhiteSpace($dbUser) -or [string]::IsNullOrWhiteSpace($dbPassword) -or
            $urlMatch.Groups[3].Value -eq 'la_exclusiva_test') {
            $items.Add([pscustomobject]@{ requisito = 'Esquema requerido V116'; estado = 'INCUMPLIDO'; detalle = 'La configuración no identifica una base comercial local.' })
        } elseif (-not $ConfirmDatabaseName.Equals($urlMatch.Groups[3].Value, [System.StringComparison]::Ordinal)) {
            $items.Add([pscustomobject]@{ requisito = 'Esquema requerido V116'; estado = 'INCUMPLIDO'; detalle = 'La confirmación no coincide; no se conectó.' })
        } else {
            try {
                $tool = Resolve-BackupTool -Name 'psql' -Path $PsqlPath
                $hostName = $urlMatch.Groups[1].Value
                $port = if ($urlMatch.Groups[2].Success) { [int]$urlMatch.Groups[2].Value } else { 5432 }
                $schema = Get-BackupPsqlOutput -PsqlPath $tool -HostName $hostName -Port $port -User $dbUser -Database $urlMatch.Groups[3].Value -Sql 'BEGIN READ ONLY; SELECT version FROM public.schema_migration ORDER BY version; ROLLBACK;' -Operation 'Lectura de esquema para preparación'
                if ($schema -contains 'V116') {
                    $items.Add([pscustomobject]@{ requisito = 'Esquema requerido V116'; estado = 'COMPROBADO'; detalle = 'V116 está registrado; no se ejecutaron migraciones.' })
                } else {
                    $items.Add([pscustomobject]@{ requisito = 'Esquema requerido V116'; estado = 'INCUMPLIDO'; detalle = 'V116 no está registrado; no se ejecutaron migraciones.' })
                }
            } catch {
                $items.Add([pscustomobject]@{ requisito = 'Esquema requerido V116'; estado = 'INCUMPLIDO'; detalle = 'La lectura de esquema falló; no se ejecutaron migraciones.' })
            }
        }
    } else {
        $items.Add([pscustomobject]@{ requisito = 'Esquema requerido V116'; estado = 'PENDIENTE'; detalle = 'Use -InspectDatabase y confirme el nombre; esta verificación no ejecuta migraciones.' })
    }
    if ([string]::IsNullOrWhiteSpace($BackupPath)) {
        $items.Add([pscustomobject]@{ requisito = 'Respaldo verificable'; estado = 'PENDIENTE'; detalle = 'No se indicó un paquete para verificar.' })
    } else {
        $verification = Test-LaExclusivaBackupBundle -BackupPath $BackupPath -PgRestorePath $PgRestorePath
        if ($verification.Status -eq 'VALIDO') {
            $items.Add([pscustomobject]@{ requisito = 'Respaldo verificable'; estado = 'COMPROBADO'; detalle = $verification.Summary })
        } elseif ($verification.Status -eq 'ERROR_CONFIGURACION') {
            $items.Add([pscustomobject]@{ requisito = 'Respaldo verificable'; estado = 'PENDIENTE'; detalle = $verification.Summary })
        } else {
            $items.Add([pscustomobject]@{ requisito = 'Respaldo verificable'; estado = 'INCUMPLIDO'; detalle = $verification.Summary })
        }
    }
    $items.Add([pscustomobject]@{ requisito = 'Autorización de migración'; estado = 'PENDIENTE'; detalle = 'No se ejecutan migraciones; antes de una ventana real, confirme destino, respaldo y autorización.' })
    $failed = @($items.ToArray() | Where-Object { $_.estado -eq 'INCUMPLIDO' }).Count
    $pending = @($items.ToArray() | Where-Object { $_.estado -eq 'PENDIENTE' }).Count
    $overall = if ($failed -gt 0) { 'NO LISTO' } elseif ($pending -gt 0) { 'PENDIENTE' } else { 'LISTO' }
    return [pscustomobject]@{ Status = $overall; Checks = @($items.ToArray()); FailedCount = $failed; PendingCount = $pending }
}

function Invoke-LaExclusivaRestoreLab {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory)][string]$BackupPath,
        [string]$DockerPath,
        [string]$PostgresImage = $script:PgImage,
        [string]$EvidencePath,
        [string]$LabDatabaseName,
        [object]$ValidatedDockerEngine,
        [ValidateRange(1,64)][int]$LabStorageGiB = 4
    )
    $evidence = [ordered]@{
        format = 'LaExclusivaRestoreEvidence'
        version = 1
        startedAtUtc = [DateTime]::UtcNow.ToString('o')
        status = 'NO_EJECUTADA'
        checks = @()
        issues = @()
    }
    $containerName = $null
    $containerStarted = $false
    $labRoot = $null
    $resolvedEvidence = $null
    $notRun = $false
    $docker = $null
    $dockerEngine = $null
    $stage = 'verificación inicial del respaldo'
    $containerCleanupSucceeded = $true
    $filesCleanupSucceeded = $true
    try {
        $verify = Test-LaExclusivaBackupBundle -BackupPath $BackupPath -SkipArchiveInspection
        if ($verify.Status -ne 'VALIDO') {
            $notRun = $true
            throw 'El respaldo no pasó la validación de archivos y manifiesto.'
        }
        $manifest = $verify.Manifest
        $dumpEntry = @($manifest.files | Where-Object { $_.kind -eq 'postgres-custom' })
        if ($dumpEntry.Count -ne 1) { $notRun = $true; throw 'El manifiesto no identifica un único volcado PostgreSQL.' }
        $archiveTmpfsGiB = [int][Math]::Max(1, [Math]::Ceiling(([double]$dumpEntry[0].sizeBytes / 1GB)) + 1)
        if ($archiveTmpfsGiB -gt 64) { $notRun = $true; throw 'El archivo excede el máximo temporal de 64 GiB del laboratorio.' }
        $stage = 'validación del entorno Docker e imagen PostgreSQL'
        $repoRoot = Get-BackupRepositoryRoot
        if ([string]::IsNullOrWhiteSpace($PostgresImage) -or $PostgresImage -notmatch '@sha256:[0-9a-f]{64}$') {
            throw 'La imagen PostgreSQL del laboratorio debe fijarse por digest SHA-256.'
        }
        if (-not $PostgresImage.StartsWith('postgres:18-', [System.StringComparison]::Ordinal)) {
            throw 'El laboratorio exige PostgreSQL 18 para coincidir con el entorno comercial validado.'
        }
        try { $docker = Resolve-BackupTool -Name 'docker' -Path $DockerPath }
        catch {
            $notRun = $true
            throw 'No está disponible Docker; no se intentó usar una base PostgreSQL existente.'
        }
        $notRun = $true
        try {
            if ($null -ne $ValidatedDockerEngine) {
                $dockerEngine = $ValidatedDockerEngine
                $engineHome = @{ HOME = [string]$dockerEngine.HomeDirectory }
                if ($dockerEngine.Platform -notin @('Windows','Linux') -or
                    -not (Test-BackupDockerLocalEndpoint -Endpoint ([string]$dockerEngine.Endpoint) -Platform ([string]$dockerEngine.Platform) -Environment $engineHome)) {
                    throw 'El endpoint Docker suministrado no es local.'
                }
            } else {
                $dockerEngine = Resolve-BackupDockerEngine -DockerPath $docker
            }
        }
        catch { throw 'No se pudo verificar un endpoint Docker local seguro; no se inició el laboratorio.' }
        $info = Invoke-BackupDockerCheckedCommand -DockerPath $docker -DockerEngine $dockerEngine -ArgumentList @('info', '--format', '{{.ServerVersion}}') -Operation 'Comprobación de Docker'
        if ([string]::IsNullOrWhiteSpace($info)) { throw 'Docker no confirmó un motor disponible.' }
        $imageInfo = Invoke-BackupDockerNativeCommand -DockerPath $docker -DockerEngine $dockerEngine -ArgumentList @('image', 'inspect', $PostgresImage, '--format', '{{.Id}}')
        if ($imageInfo.ExitCode -ne 0 -or [string]::IsNullOrWhiteSpace($imageInfo.Output)) {
            throw 'La imagen PostgreSQL fijada por digest no está disponible localmente; el laboratorio no la descarga automáticamente.'
        }
        $notRun = $false
        $id = [Guid]::NewGuid().ToString('N')
        $containerName = 'laexclusiva-restore-' + $id.Substring(0, 16)
        if ([string]::IsNullOrWhiteSpace($LabDatabaseName)) { $LabDatabaseName = 'la_exclusiva_restore_' + $id.Substring(0, 12) }
        if ($LabDatabaseName -notmatch '^la_exclusiva_restore_[a-f0-9]{12}$') {
            throw 'El nombre de base de laboratorio debe ser nuevo y generado para esta ejecución.'
        }
        $tempBase = [System.IO.Path]::GetFullPath([System.IO.Path]::GetTempPath())
        $labRoot = Join-Path $tempBase ('laexclusiva-restore-' + $id)
        Assert-BackupPathOutsideRepository -Path $labRoot -RepositoryRoot $repoRoot
        Assert-BackupNoReparsePoint -Path $labRoot
        if (Test-Path -LiteralPath $labRoot) { throw 'La carpeta temporal de laboratorio ya existe.' }
        New-Item -ItemType Directory -Path $labRoot -ErrorAction Stop | Out-Null
        $stage = 'preparación de copias temporales de archivos'
        $backupRoot = [System.IO.Path]::GetFullPath($BackupPath)
        $imageDir = Join-Path $labRoot 'product-images'
        $reportDir = Join-Path $labRoot 'reports'
        New-Item -ItemType Directory -Path $imageDir -ErrorAction Stop | Out-Null
        New-Item -ItemType Directory -Path $reportDir -ErrorAction Stop | Out-Null
        foreach ($entry in $manifest.files) {
            if ($entry.kind -eq 'product-image') {
                $source = ConvertTo-BackupRelativePath -BaseDirectory $backupRoot -RelativePath $entry.path
                $dest = Join-Path $imageDir ([System.IO.Path]::GetFileName($entry.path))
                [System.IO.File]::Copy($source, $dest, $false)
                if ((Get-Item -LiteralPath $dest -Force).Length -ne [long]$entry.sizeBytes -or
                    (Get-BackupSha256 -Path $dest) -cne [string]$entry.sha256) {
                    throw 'Una fotografía copiada al laboratorio no coincide con el manifiesto.'
                }
            } elseif ($entry.kind -eq 'report') {
                $source = ConvertTo-BackupRelativePath -BaseDirectory $backupRoot -RelativePath $entry.path
                $relative = $entry.path.Substring('reports/'.Length).Replace('/', [System.IO.Path]::DirectorySeparatorChar)
                $dest = Join-Path $reportDir $relative
                $parent = Split-Path -Path $dest -Parent
                if (-not (Test-Path -LiteralPath $parent -PathType Container)) { New-Item -ItemType Directory -Path $parent -Force -ErrorAction Stop | Out-Null }
                [System.IO.File]::Copy($source, $dest, $false)
                if ((Get-Item -LiteralPath $dest -Force).Length -ne [long]$entry.sizeBytes -or
                    (Get-BackupSha256 -Path $dest) -cne [string]$entry.sha256) {
                    throw 'Un PDF copiado al laboratorio no coincide con el manifiesto.'
                }
            }
        }
        $evidence.backupId = [string]$manifest.backupId
        $evidence.postgresImage = $PostgresImage
        $evidence.isolation = [ordered]@{ network = 'none'; publishedPorts = 0; destructiveRestoreOptions = @(); postgresTmpfsGiB = $LabStorageGiB; archiveTmpfsGiB = $archiveTmpfsGiB }
        $stage = 'inicio del clúster PostgreSQL aislado'
        $runArgs = @('run', '--pull=never', '--detach', '--rm', '--name', $containerName, '--network', 'none',
            '--tmpfs', ('/var/lib/postgresql:rw,nosuid,nodev,size=' + $LabStorageGiB + 'g'),
            '--tmpfs', ('/tmp:rw,nosuid,nodev,size=' + $archiveTmpfsGiB + 'g'),
            '--volume', ($backupRoot + ':/backup-input:ro'),
            '--env', 'POSTGRES_HOST_AUTH_METHOD=trust',
            '--env', 'POSTGRES_DB=postgres',
            $PostgresImage, 'postgres', '-c', 'listen_addresses=127.0.0.1', '-c', 'port=55432',
            '-c', ('cluster_name=' + $containerName))
        $runOutput = Invoke-BackupDockerCheckedCommand -DockerPath $docker -DockerEngine $dockerEngine -ArgumentList $runArgs -Operation 'Creación del clúster temporal aislado'
        $containerStarted = $true
        if ([string]::IsNullOrWhiteSpace($runOutput)) { throw 'Docker no devolvió la identidad del contenedor temporal.' }
        $stage = 'espera del clúster PostgreSQL aislado'
        $ready = $false
        for ($attempt = 0; $attempt -lt 45; $attempt++) {
            $probe = Invoke-BackupDockerNativeCommand -DockerPath $docker -DockerEngine $dockerEngine -ArgumentList @('exec', $containerName, 'pg_isready', '-h', '127.0.0.1', '-p', '55432', '-U', 'postgres', '-d', 'postgres')
            if ($probe.ExitCode -eq 0) { $ready = $true; break }
            Start-Sleep -Milliseconds 500
        }
        if (-not $ready) { throw 'El PostgreSQL temporal no quedó disponible dentro del tiempo permitido.' }
        $stage = 'comprobación de destino nuevo y restauración transaccional'
        $existsSql = "SELECT count(*) FROM pg_catalog.pg_database WHERE datname = '$LabDatabaseName';"
        $exists = Invoke-BackupDockerCheckedCommand -DockerPath $docker -DockerEngine $dockerEngine -ArgumentList @('exec', $containerName, 'psql', '-X', '-q', '-A', '-t', '-v', 'ON_ERROR_STOP=1', '-h', '127.0.0.1', '-p', '55432', '-U', 'postgres', '-d', 'postgres', '-c', $existsSql) -Operation 'Comprobación de inexistencia de la base de ensayo'
        if ($exists.Trim() -ne '0') { throw 'La base de restauración ya existe; no se modifica ni se elimina.' }
        [void](Invoke-BackupDockerCheckedCommand -DockerPath $docker -DockerEngine $dockerEngine -ArgumentList @('exec', $containerName, 'createdb', '-h', '127.0.0.1', '-p', '55432', '-U', 'postgres', $LabDatabaseName) -Operation 'Creación de base nueva de ensayo')
        $stage = 'copia e inspección del volcado'
        [void](Invoke-BackupDockerCheckedCommand -DockerPath $docker -DockerEngine $dockerEngine -ArgumentList @('exec', $containerName, 'cp', '--', '/backup-input/database.dump', '/tmp/backup.dump') -Operation 'Copia del volcado al tmpfs del laboratorio')
        $archiveList = Invoke-BackupDockerCheckedCommand -DockerPath $docker -DockerEngine $dockerEngine -ArgumentList @('exec', $containerName, 'pg_restore', '--list', '/tmp/backup.dump') -Operation 'Inspección del volcado dentro del laboratorio'
        if ($archiveList -notmatch 'pg_restore|TOC Entries|Dumped from database') { throw 'El volcado no tiene entradas restaurables.' }
        $restoreArgs = @('exec', $containerName, 'pg_restore', '--no-owner', '--no-privileges', '--exit-on-error', '--single-transaction', '-h', '127.0.0.1', '-p', '55432', '-U', 'postgres', '-d', $LabDatabaseName, '/tmp/backup.dump')
        $stage = 'restauración PostgreSQL transaccional'
        [void](Invoke-BackupDockerCheckedCommand -DockerPath $docker -DockerEngine $dockerEngine -ArgumentList $restoreArgs -Operation 'Restauración de prueba')
        $stage = 'comparación de esquema, conteos y referencias restauradas'
        $versionOutput = Invoke-BackupDockerCheckedCommand -DockerPath $docker -DockerEngine $dockerEngine -ArgumentList @('exec', $containerName, 'psql', '-X', '-q', '-A', '-t', '-v', 'ON_ERROR_STOP=1', '-h', '127.0.0.1', '-p', '55432', '-U', 'postgres', '-d', $LabDatabaseName, '-c', 'SELECT version FROM public.schema_migration ORDER BY version;') -Operation 'Validación de migraciones restauradas'
        $restoredVersions = @($versionOutput -split '\r?\n' | ForEach-Object { $_.Trim() } | Where-Object { $_ -ne '' })
        if (($restoredVersions -join ',') -cne (@($manifest.schemaVersions) -join ',')) { throw 'Las versiones restauradas no coinciden con el manifiesto.' }
        if ($restoredVersions -notcontains 'V116') { throw 'El esquema restaurado no alcanza V116.' }
        $tableChecks = New-Object 'System.Collections.Generic.List[object]'
        foreach ($entry in $manifest.tableRowCounts) {
            if ($entry.table -notmatch '^public\.[A-Za-z_][A-Za-z0-9_$]*$') { throw 'El manifiesto contiene un nombre de tabla no permitido.' }
            $tableName = $entry.table.Substring('public.'.Length)
            $query = "SET TIME ZONE 'UTC'; SET DateStyle TO 'ISO, YMD'; SELECT count(*)::text || '|' || COALESCE(bit_xor(hashtextextended(to_jsonb(row_data)::text, 0)), 0)::text || '|' || COALESCE(sum(hashtextextended(to_jsonb(row_data)::text, 1)::numeric), 0)::text FROM public.`"$($tableName.Replace('"', '""'))`" AS row_data;"
            $count = Invoke-BackupDockerCheckedCommand -DockerPath $docker -DockerEngine $dockerEngine -ArgumentList @('exec', $containerName, 'psql', '-X', '-q', '-A', '-t', '-v', 'ON_ERROR_STOP=1', '-h', '127.0.0.1', '-p', '55432', '-U', 'postgres', '-d', $LabDatabaseName, '-c', $query) -Operation 'Validación de conteos restaurados'
            $parts = $count.Trim().Split('|')
            if ($parts.Count -ne 3 -or [long]$parts[0] -ne [long]$entry.rows -or
                ($parts[1] + '|' + $parts[2]) -cne [string]$entry.contentFingerprint) {
                throw 'Los datos de una tabla restaurada no coinciden con el manifiesto.'
            }
            $tableChecks.Add([pscustomobject]@{ table = $entry.table; rows = [long]$entry.rows; status = 'coincide' })
        }
        $imageReferences = Invoke-BackupDockerCheckedCommand -DockerPath $docker -DockerEngine $dockerEngine -ArgumentList @('exec', $containerName, 'psql', '-X', '-q', '-A', '-t', '-v', 'ON_ERROR_STOP=1', '-h', '127.0.0.1', '-p', '55432', '-U', 'postgres', '-d', $LabDatabaseName, '-c', 'SELECT image_filename FROM public.beer_product WHERE image_filename IS NOT NULL ORDER BY image_filename;') -Operation 'Validación de referencias de fotografías restauradas'
        $restoredImages = @($imageReferences -split '\r?\n' | ForEach-Object { $_.Trim() } | Where-Object { $_ -ne '' })
        if (($restoredImages -join ',') -cne (@($manifest.referencedProductImages) -join ',')) { throw 'Las referencias de fotografía restauradas no coinciden con el manifiesto.' }
        foreach ($filename in $restoredImages) {
            $restoredImagePath = Join-Path $imageDir $filename
            if (-not (Test-Path -LiteralPath $restoredImagePath -PathType Leaf)) { throw 'Falta una fotografía referenciada por el esquema restaurado.' }
            if ((Get-BackupSha256 -Path $restoredImagePath) -cne [System.IO.Path]::GetFileNameWithoutExtension($filename)) {
                throw 'La fotografía restaurada no coincide con su referencia SHA-256.'
            }
        }
        $restoredReportCount = @(Get-ChildItem -LiteralPath $reportDir -File -Recurse -ErrorAction Stop).Count
        $expectedReportCount = @($manifest.files | Where-Object { $_.kind -eq 'report' }).Count
        if ($restoredReportCount -ne $expectedReportCount) { throw 'La cantidad de PDF copiados al laboratorio no coincide con el manifiesto.' }
        $evidence.checks = @(
            [pscustomobject]@{ name = 'pg_restore --list'; status = 'aprobada' },
            [pscustomobject]@{ name = 'restore --exit-on-error --single-transaction'; status = 'aprobada' },
            [pscustomobject]@{ name = 'migraciones hasta V116'; status = 'aprobada' },
            [pscustomobject]@{ name = 'contenido y cantidades de tablas'; status = 'aprobada'; tableCount = $tableChecks.Count; algorithm = 'pg-hashtextextended-xor-sum-v1' },
            [pscustomobject]@{ name = 'referencias de fotografías'; status = 'aprobada'; imageCount = $restoredImages.Count },
            [pscustomobject]@{ name = 'archivos PDF y sus hashes'; status = 'aprobada'; pdfCount = $restoredReportCount }
        )
        $evidence.status = 'APROBADA'
    } catch {
        if ($notRun) {
            $evidence.status = 'NO_EJECUTADA'
            $evidence.issues = @('El laboratorio seguro no estaba disponible o el paquete previo no superó sus controles.')
        } else {
            $evidence.status = 'FALLIDA'
            $evidence.issues = @('La restauración de prueba no pudo completar todas las comprobaciones.', ('Falló la etapa: ' + $stage + '.'))
        }
    } finally {
        if ($containerStarted -and -not [string]::IsNullOrWhiteSpace($containerName) -and $containerName -match '^laexclusiva-restore-[a-f0-9]{16}$') {
            try {
                $stopResult = Invoke-BackupDockerNativeCommand -DockerPath $docker -DockerEngine $dockerEngine -ArgumentList @('stop', '--time', '5', $containerName)
                if ($stopResult.ExitCode -ne 0) { throw 'Stop returned non-zero.' }
            } catch { $containerCleanupSucceeded = $false; $evidence.status = 'FALLIDA'; $evidence.issues += @('No se confirmó la detención del contenedor efímero.') }
        }
        if (-not [string]::IsNullOrWhiteSpace($labRoot) -and (Test-Path -LiteralPath $labRoot -PathType Container)) {
            $tempBase = [System.IO.Path]::GetFullPath([System.IO.Path]::GetTempPath())
            if ((Test-BackupPathWithin -Path $labRoot -Root $tempBase) -and (Split-Path $labRoot -Leaf).StartsWith('laexclusiva-restore-')) {
                try {
                    Assert-BackupTreeNoReparsePoint -Directory $labRoot
                    Remove-Item -LiteralPath $labRoot -Recurse -Force -ErrorAction Stop
                } catch { $filesCleanupSucceeded = $false; $evidence.status = 'FALLIDA'; $evidence.issues += @('No se confirmó la limpieza de los archivos temporales.') }
            } else {
                $filesCleanupSucceeded = $false
                $evidence.status = 'FALLIDA'
                $evidence.issues += @('La ruta temporal no pasó la validación antes de limpiar.')
            }
        }
        $evidence.cleanup = [ordered]@{ containerStopped = $containerCleanupSucceeded; temporaryFilesRemoved = $filesCleanupSucceeded }
        $evidence.completedAtUtc = [DateTime]::UtcNow.ToString('o')
        if ([string]::IsNullOrWhiteSpace($EvidencePath)) {
            $parent = Split-Path -Path ([System.IO.Path]::GetFullPath($BackupPath)) -Parent
            $EvidencePath = Join-Path $parent ('restore-evidence-' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssZ') + '-' + [Guid]::NewGuid().ToString('N').Substring(0,8) + '.json')
        }
        try {
            $resolvedEvidence = [System.IO.Path]::GetFullPath($EvidencePath)
            Assert-BackupPathOutsideRepository -Path $resolvedEvidence
            Assert-BackupNoReparsePoint -Path $resolvedEvidence
            if (Test-BackupPathWithin -Path $resolvedEvidence -Root ([System.IO.Path]::GetFullPath($BackupPath))) {
                throw 'La evidencia debe guardarse fuera del paquete para conservarlo verificable.'
            }
            if (Test-Path -LiteralPath $resolvedEvidence) { throw 'El archivo de evidencia ya existe; no se sobrescribe.' }
            $evidenceParent = Split-Path -Path $resolvedEvidence -Parent
            if (-not (Test-Path -LiteralPath $evidenceParent -PathType Container)) { New-Item -ItemType Directory -Path $evidenceParent -Force -ErrorAction Stop | Out-Null }
            $utf8 = New-Object System.Text.UTF8Encoding($false)
            [System.IO.File]::WriteAllText($resolvedEvidence, (ConvertTo-Json -InputObject $evidence -Depth 20), $utf8)
        } catch {
            $resolvedEvidence = $null
            $evidence.status = 'FALLIDA'
            $evidence.issues += @('No se pudo conservar el archivo de evidencia.')
        }
    }
    if ($evidence.status -eq 'APROBADA') {
        return [pscustomobject]@{ Status = 'APROBADA'; Summary = 'La restauración de prueba aislada fue verificada y los recursos temporales se limpiaron.'; EvidencePath = $resolvedEvidence; Checks = @($evidence.checks); CleanupSucceeded = $true }
    }
    return [pscustomobject]@{ Status = $evidence.status; Summary = 'La restauración no terminó con todas las comprobaciones aprobadas; no se declara éxito.'; EvidencePath = $resolvedEvidence; Checks = @($evidence.checks); Issues = @($evidence.issues); CleanupSucceeded = ($containerCleanupSucceeded -and $filesCleanupSucceeded) }
}



function Get-BackupRepositoryRoot {
    return [System.IO.Path]::GetFullPath((Split-Path (Split-Path $PSScriptRoot -Parent) -Parent))
}

function Get-BackupDefaultImagesDirectory {
    if (-not [string]::IsNullOrWhiteSpace($env:LAEXCLUSIVA_PRODUCT_IMAGES_DIR)) {
        return [System.IO.Path]::GetFullPath($env:LAEXCLUSIVA_PRODUCT_IMAGES_DIR.Trim())
    }
    return [System.IO.Path]::GetFullPath((Join-Path $HOME 'La Exclusiva\Productos'))
}

function Get-BackupDefaultReportsDirectory {
    if (-not [string]::IsNullOrWhiteSpace($env:LAEXCLUSIVA_REPORTS_DIR)) {
        return [System.IO.Path]::GetFullPath($env:LAEXCLUSIVA_REPORTS_DIR.Trim())
    }
    return [System.IO.Path]::GetFullPath((Join-Path $HOME 'La Exclusiva\Reportes'))
}

function Get-BackupDefaultDestination {
    return [System.IO.Path]::GetFullPath((Join-Path $HOME 'La Exclusiva\Respaldos'))
}

function Test-BackupPathWithin {
    param([Parameter(Mandatory)][string]$Path, [Parameter(Mandatory)][string]$Root)
    $fullPath = [System.IO.Path]::GetFullPath($Path)
    $fullRoot = [System.IO.Path]::GetFullPath($Root)
    if ($fullPath.Equals($fullRoot, [System.StringComparison]::OrdinalIgnoreCase)) { return $true }
    $separator = [System.IO.Path]::DirectorySeparatorChar
    if (-not $fullRoot.EndsWith([string]$separator)) { $fullRoot += $separator }
    return $fullPath.StartsWith($fullRoot, [System.StringComparison]::OrdinalIgnoreCase)
}

function Assert-BackupPathOutsideRepository {
    param([Parameter(Mandatory)][string]$Path, [string]$RepositoryRoot = (Get-BackupRepositoryRoot))
    if (Test-BackupPathWithin -Path $Path -Root $RepositoryRoot) {
        throw 'La ruta de respaldo o evidencia debe estar fuera del repositorio.'
    }
}

function Assert-BackupPathsDisjoint {
    param([Parameter(Mandatory)][string[]]$Paths)
    for ($left = 0; $left -lt $Paths.Count; $left++) {
        for ($right = $left + 1; $right -lt $Paths.Count; $right++) {
            if ((Test-BackupPathWithin -Path $Paths[$left] -Root $Paths[$right]) -or
                (Test-BackupPathWithin -Path $Paths[$right] -Root $Paths[$left])) {
                throw 'El destino del respaldo y las carpetas de origen deben ser independientes y no superponerse.'
            }
        }
    }
}

function Assert-BackupNoReparsePoint {
    param([Parameter(Mandatory)][string]$Path)
    $current = [System.IO.Path]::GetFullPath($Path)
    while (-not [string]::IsNullOrWhiteSpace($current)) {
        if (Test-Path -LiteralPath $current) {
            $item = Get-Item -LiteralPath $current -Force -ErrorAction Stop
            if (($item.Attributes -band [System.IO.FileAttributes]::ReparsePoint) -ne 0) {
                throw 'La ruta contiene un enlace o punto de reanálisis y no es aceptable.'
            }
        }
        $parent = Split-Path -Path $current -Parent
        if ([string]::IsNullOrWhiteSpace($parent) -or $parent.Equals($current, [System.StringComparison]::OrdinalIgnoreCase)) { break }
        $current = $parent
    }
}

function Assert-BackupTreeNoReparsePoint {
    param([Parameter(Mandatory)][string]$Directory)
    $root = [System.IO.Path]::GetFullPath($Directory)
    $pending = New-Object 'System.Collections.Generic.Stack[string]'
    $pending.Push($root)
    while ($pending.Count -gt 0) {
        $current = $pending.Pop()
        foreach ($item in Get-ChildItem -LiteralPath $current -Force -ErrorAction Stop) {
            if (($item.Attributes -band [System.IO.FileAttributes]::ReparsePoint) -ne 0) { throw 'El árbol temporal contiene un enlace no permitido.' }
            if ($item.PSIsContainer) { $pending.Push($item.FullName) }
        }
    }
}

function Get-BackupSafeFiles {
    param([Parameter(Mandatory)][string]$Directory, [Parameter(Mandatory)][ValidateSet('product-image','report')][string]$Kind)
    $root = [System.IO.Path]::GetFullPath($Directory)
    if (-not (Test-Path -LiteralPath $root -PathType Container)) {
        throw "No existe el directorio configurado para $Kind."
    }
    Assert-BackupNoReparsePoint -Path $root
    $pending = New-Object 'System.Collections.Generic.Stack[string]'
    $pending.Push($root)
    $files = New-Object 'System.Collections.Generic.List[object]'
    while ($pending.Count -gt 0) {
        $current = $pending.Pop()
        foreach ($item in Get-ChildItem -LiteralPath $current -Force -ErrorAction Stop) {
            if (($item.Attributes -band [System.IO.FileAttributes]::ReparsePoint) -ne 0) {
                throw "El directorio de $Kind contiene un enlace no permitido."
            }
            if ($item.PSIsContainer) {
                $pending.Push($item.FullName)
                continue
            }
            if (-not $item.Name -or $item.Length -lt 0) { throw "El directorio de $Kind contiene una entrada no válida." }
            $relative = $item.FullName.Substring($root.TrimEnd([System.IO.Path]::DirectorySeparatorChar, [System.IO.Path]::AltDirectorySeparatorChar).Length).TrimStart([System.IO.Path]::DirectorySeparatorChar, [System.IO.Path]::AltDirectorySeparatorChar)
            $relative = $relative.Replace([System.IO.Path]::DirectorySeparatorChar, '/').Replace([System.IO.Path]::AltDirectorySeparatorChar, '/')
            if ($Kind -eq 'product-image' -and $item.Name -notmatch '^[0-9a-f]{64}\.(png|jpg)$') {
                throw 'El almacén contiene una referencia de fotografía con nombre o extensión no válida.'
            }
            if ($Kind -eq 'product-image' -and $relative.Contains('/')) {
                throw 'Las fotografías deben estar directamente en la carpeta configurada, como exige el almacén local.'
            }
            if ($Kind -eq 'product-image') { Assert-BackupProductImage -Path $item.FullName }
            if ($Kind -eq 'report' -and $item.Extension -notmatch '^\.[pP][dD][fF]$') {
                throw 'La carpeta de reportes contiene un archivo que no es PDF.'
            }
            $files.Add([pscustomobject]@{ FullName = $item.FullName; RelativePath = $relative; Name = $item.Name; Kind = $Kind })
        }
    }
    return ,$files.ToArray()
}

function Get-BackupSha256 {
    param([Parameter(Mandatory)][string]$Path)
    $stream = [System.IO.File]::OpenRead($Path)
    try {
        $sha = [System.Security.Cryptography.SHA256]::Create()
        try {
            return ([System.BitConverter]::ToString($sha.ComputeHash($stream))).Replace('-', '').ToLowerInvariant()
        } finally { $sha.Dispose() }
    } finally { $stream.Dispose() }
}

function Assert-BackupProductImage {
    param([Parameter(Mandatory)][string]$Path)
    $item = Get-Item -LiteralPath $Path -Force -ErrorAction Stop
    if ($item.Length -lt 3 -or $item.Length -gt 5MB) { throw 'El tamaño de la fotografía está fuera del límite del almacén local.' }
    $extension = [System.IO.Path]::GetExtension($Path).ToLowerInvariant()
    $stream = [System.IO.File]::OpenRead($Path)
    try {
        if ($extension -eq '.png') {
            if ($item.Length -lt 8) { throw 'La firma PNG está truncada.' }
            $signature = New-Object byte[] 8
            if ($stream.Read($signature, 0, 8) -ne 8 -or
                ([System.BitConverter]::ToString($signature)) -cne '89-50-4E-47-0D-0A-1A-0A') {
                throw 'La firma PNG no es válida.'
            }
        } elseif ($extension -eq '.jpg') {
            $signature = New-Object byte[] 3
            if ($stream.Read($signature, 0, 3) -ne 3 -or
                ([System.BitConverter]::ToString($signature)) -cne 'FF-D8-FF') {
                throw 'La firma JPEG no es válida.'
            }
        } else { throw 'La extensión de fotografía no es válida.' }
    } finally { $stream.Dispose() }
}

function Invoke-BackupNativeCommand {
    param([Parameter(Mandatory)][string]$FilePath, [Parameter(Mandatory)][string[]]$ArgumentList)
    if ($null -ne $script:BackupNativeCommandOverride) {
        return & $script:BackupNativeCommandOverride $FilePath $ArgumentList
    }
    $output = @(& $FilePath @ArgumentList 2>&1)
    $exitCode = 0
    if ($null -ne $LASTEXITCODE) { $exitCode = [int]$LASTEXITCODE }
    $text = [string]::Join([System.Environment]::NewLine, @($output | ForEach-Object { $_.ToString() }))
    return [pscustomobject]@{ ExitCode = $exitCode; Output = $text }
}

function Get-BackupDockerPlatform {
    if ([Environment]::OSVersion.Platform -eq [PlatformID]::Win32NT) { return 'Windows' }
    try {
        if ([System.Runtime.InteropServices.RuntimeInformation]::IsOSPlatform([System.Runtime.InteropServices.OSPlatform]::Linux)) { return 'Linux' }
    } catch { }
    return 'Unsupported'
}

function Get-BackupDockerEnvironmentValue {
    param([hashtable]$Environment, [Parameter(Mandatory)][string]$Name)
    if ($null -ne $Environment) {
        if ($Environment.ContainsKey($Name) -and $null -ne $Environment[$Name]) { return [string]$Environment[$Name] }
        return ''
    }
    $value = [Environment]::GetEnvironmentVariable($Name, [EnvironmentVariableTarget]::Process)
    if ($null -eq $value) { return '' }
    return [string]$value
}

function Test-BackupDockerLocalEndpoint {
    param([Parameter(Mandatory)][string]$Endpoint, [Parameter(Mandatory)][string]$Platform, [hashtable]$Environment)
    if ([string]::IsNullOrWhiteSpace($Endpoint) -or $Endpoint -match '[\x00-\x20\x7f]') { return $false }
    if ($Platform -eq 'Windows') {
        return $Endpoint -match '(?i)^npipe:////\./pipe/(docker_engine|dockerDesktopLinuxEngine)$'
    }
    if ($Platform -ne 'Linux' -or -not $Endpoint.StartsWith('unix://', [System.StringComparison]::Ordinal)) { return $false }
    $path = $Endpoint.Substring('unix://'.Length)
    if ($path -in @('/var/run/docker.sock','/run/docker.sock')) { return $true }
    if ($path -match '^/run/user/[0-9]+/docker\.sock$') { return $true }
    $home = Get-BackupDockerEnvironmentValue -Environment $Environment -Name 'HOME'
    if (-not [string]::IsNullOrWhiteSpace($home)) {
        try {
            $desktopPath = [System.IO.Path]::GetFullPath((Join-Path $home '.docker/desktop/docker.sock')).Replace('\','/')
            if ($path.Equals($desktopPath, [System.StringComparison]::Ordinal)) { return $true }
        } catch { }
    }
    return $false
}

function Resolve-BackupDockerEngine {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory)][string]$DockerPath,
        [ValidateSet('Windows','Linux')][string]$Platform = (Get-BackupDockerPlatform),
        [hashtable]$Environment
    )
    if ($Platform -notin @('Windows','Linux')) { throw 'La plataforma Docker no se puede verificar.' }
    $dockerHost = Get-BackupDockerEnvironmentValue -Environment $Environment -Name 'DOCKER_HOST'
    $dockerContext = Get-BackupDockerEnvironmentValue -Environment $Environment -Name 'DOCKER_CONTEXT'
    if (($dockerHost.Length -gt 0 -and [string]::IsNullOrWhiteSpace($dockerHost)) -or
        ($dockerContext.Length -gt 0 -and [string]::IsNullOrWhiteSpace($dockerContext))) {
        throw 'DOCKER_HOST o DOCKER_CONTEXT contiene un valor en blanco no verificable.'
    }

    $shown = Invoke-BackupNativeCommand -FilePath $DockerPath -ArgumentList @('context','show')
    if ($null -eq $shown -or $shown.ExitCode -ne 0) { throw 'No se pudo inspeccionar el contexto Docker activo.' }
    $shownContext = ([string]$shown.Output).Trim([char[]]@([char]13,[char]10))
    if ([string]::IsNullOrWhiteSpace($shownContext) -or $shownContext -match '[\r\n\x00]') { throw 'El contexto Docker activo no es verificable.' }
    if ($shownContext -notmatch '^[A-Za-z0-9_.+-]+$') { throw 'El nombre del contexto Docker activo no tiene un formato permitido.' }

    if (-not [string]::IsNullOrWhiteSpace($dockerContext)) {
        if ($dockerContext -match '[\r\n\x00]' -or $dockerContext -cne $shownContext) { throw 'DOCKER_CONTEXT no coincide con el contexto que informa Docker.' }
        $activeContext = $dockerContext
    } else {
        $activeContext = $shownContext
    }
    $inspected = Invoke-BackupNativeCommand -FilePath $DockerPath -ArgumentList @('context','inspect','--format','{{.Endpoints.docker.Host}}',$activeContext)
    if ($null -eq $inspected -or $inspected.ExitCode -ne 0) { throw 'No se pudo inspeccionar el endpoint del contexto Docker.' }
    $contextEndpoint = ([string]$inspected.Output).Trim([char[]]@([char]13,[char]10))
    if ([string]::IsNullOrWhiteSpace($contextEndpoint) -or $contextEndpoint -match '[\r\n\x00]') { throw 'El endpoint del contexto Docker no es verificable.' }

    # Docker documents DOCKER_CONTEXT as taking precedence over DOCKER_HOST.
    $endpointSource = 'context'
    $effectiveEndpoint = $contextEndpoint
    if ([string]::IsNullOrWhiteSpace($dockerContext) -and -not [string]::IsNullOrWhiteSpace($dockerHost)) {
        $endpointSource = 'DOCKER_HOST'
        $effectiveEndpoint = $dockerHost
    }
    if (-not (Test-BackupDockerLocalEndpoint -Endpoint $effectiveEndpoint -Platform $Platform -Environment $Environment)) {
        throw 'El endpoint Docker efectivo no pertenece a una lista local verificable.'
    }
    return [pscustomobject]@{
        ContextName = $activeContext
        ContextEndpoint = $contextEndpoint
        Endpoint = $effectiveEndpoint
        EndpointSource = $endpointSource
        Platform = $Platform
        HomeDirectory = Get-BackupDockerEnvironmentValue -Environment $Environment -Name 'HOME'
    }
}

function Invoke-BackupDockerNativeCommand {
    param(
        [Parameter(Mandatory)][string]$DockerPath,
        [Parameter(Mandatory)]$DockerEngine,
        [Parameter(Mandatory)][string[]]$ArgumentList
    )
    $endpointEnvironment = @{ HOME = [string]$DockerEngine.HomeDirectory }
    if (-not (Test-BackupDockerLocalEndpoint -Endpoint ([string]$DockerEngine.Endpoint) -Platform ([string]$DockerEngine.Platform) -Environment $endpointEnvironment)) {
        throw 'El destino Docker fijado ya no pasa la validación local.'
    }
    if ($ArgumentList.Count -eq 0 -or $ArgumentList[0] -in @('--host','-H','--context','-c')) {
        throw 'No se permite cambiar el motor Docker en un comando fijado.'
    }
    $saved = @{}
    foreach ($name in @('DOCKER_HOST','DOCKER_CONTEXT','DOCKER_TLS_VERIFY','DOCKER_CERT_PATH')) {
        $saved[$name] = [Environment]::GetEnvironmentVariable($name, [EnvironmentVariableTarget]::Process)
        [Environment]::SetEnvironmentVariable($name, $null, [EnvironmentVariableTarget]::Process)
    }
    try {
        $pinnedArguments = @('--host',[string]$DockerEngine.Endpoint) + @($ArgumentList)
        return Invoke-BackupNativeCommand -FilePath $DockerPath -ArgumentList $pinnedArguments
    } finally {
        foreach ($name in $saved.Keys) {
            [Environment]::SetEnvironmentVariable($name, $saved[$name], [EnvironmentVariableTarget]::Process)
        }
    }
}

function Invoke-BackupDockerCheckedCommand {
    param(
        [Parameter(Mandatory)][string]$DockerPath,
        [Parameter(Mandatory)]$DockerEngine,
        [Parameter(Mandatory)][string[]]$ArgumentList,
        [Parameter(Mandatory)][string]$Operation
    )
    $result = Invoke-BackupDockerNativeCommand -DockerPath $DockerPath -DockerEngine $DockerEngine -ArgumentList $ArgumentList
    if ($null -eq $result -or $result.ExitCode -ne 0) { throw "$Operation falló. No se expuso la salida de Docker." }
    return [string]$result.Output
}

function Resolve-BackupTool {
    param([Parameter(Mandatory)][string]$Name, [string]$Path)
    if (-not [string]::IsNullOrWhiteSpace($Path)) {
        $full = [System.IO.Path]::GetFullPath($Path)
        if (-not (Test-Path -LiteralPath $full -PathType Leaf)) { throw "No se encontró la herramienta requerida: $Name." }
        return $full
    }
    $command = Get-Command $Name -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($null -eq $command) { throw "No se encontró la herramienta requerida: $Name." }
    return $command.Source
}

function Invoke-BackupCheckedCommand {
    param([Parameter(Mandatory)][string]$FilePath, [Parameter(Mandatory)][string[]]$ArgumentList, [Parameter(Mandatory)][string]$Operation)
    $result = Invoke-BackupNativeCommand -FilePath $FilePath -ArgumentList $ArgumentList
    if ($null -eq $result -or $result.ExitCode -ne 0) { throw "$Operation falló. No se expuso la salida de la herramienta." }
    return $result.Output
}

function Get-BackupToolVersion {
    param([Parameter(Mandatory)][string]$Path, [Parameter(Mandatory)][string]$Name)
    $text = Invoke-BackupCheckedCommand -FilePath $Path -ArgumentList @('--version') -Operation "Lectura de versión de $Name"
    $line = @($text -split '\r?\n' | Where-Object { -not [string]::IsNullOrWhiteSpace($_) } | Select-Object -First 1)
    if ($line.Count -eq 0 -or $line[0] -notmatch '(\d+\.\d+(?:\.\d+)*)') { throw "No se pudo interpretar la versión de $Name." }
    return [pscustomobject]@{ Text = $line[0].Trim(); Number = $Matches[1]; Major = [int]($Matches[1].Split('.')[0]) }
}

function Get-BackupPsqlOutput {
    param([string]$PsqlPath, [string]$HostName, [int]$Port, [string]$User, [string]$Database, [string]$Sql, [string]$Operation)
    $args = @('-X', '-w', '-q', '-A', '-t', '-v', 'ON_ERROR_STOP=1', '-h', $HostName, '-p', [string]$Port, '-U', $User, '-d', $Database, '-c', $Sql)
    $text = Invoke-BackupCheckedCommand -FilePath $PsqlPath -ArgumentList $args -Operation $Operation
    $lines = @($text -split '\r?\n' | ForEach-Object { $_.Trim() } | Where-Object { $_ -ne '' })
    return ,$lines
}

function Get-BackupDatabaseSnapshot {
    param([string]$PsqlPath, [string]$HostName, [int]$Port, [string]$User, [string]$Database)
    $connectionSql = "SELECT current_database() || '|' || COALESCE(host(inet_server_addr()), '') || '|' || COALESCE(inet_server_port()::text, '') || '|' || current_setting('server_version_num');"
    $connection = Get-BackupPsqlOutput -PsqlPath $PsqlPath -HostName $HostName -Port $Port -User $User -Database $Database -Sql $connectionSql -Operation 'Validación del destino PostgreSQL'
    if ($connection.Count -ne 1) { throw 'No se pudo identificar el servidor y la base de destino.' }
    $fields = $connection[0].Split('|')
    if ($fields.Count -ne 4) { throw 'La respuesta de PostgreSQL no tiene el formato esperado.' }
    if (-not $fields[0].Equals($Database, [System.StringComparison]::Ordinal)) { throw 'La conexión llegó a una base distinta de la indicada.' }
    if ($fields[1] -notin @('127.0.0.1', '::1') -or [int]$fields[2] -ne $Port) { throw 'El servidor PostgreSQL no coincide con el destino local exacto.' }
    $serverVersionNum = [int]$fields[3]
    $serverMajor = [int][Math]::Floor($serverVersionNum / 10000)
    $serverMinor = if ($serverMajor -ge 10) { $serverVersionNum % 10000 } else { [int][Math]::Floor(($serverVersionNum % 10000) / 100) }
    $versions = Get-BackupPsqlOutput -PsqlPath $PsqlPath -HostName $HostName -Port $Port -User $User -Database $Database -Sql 'SELECT version FROM public.schema_migration ORDER BY version;' -Operation 'Lectura de versiones de esquema'
    if ($versions -notcontains 'V116') { throw 'La base no registra el esquema requerido hasta V116.' }
    $tableRows = Get-BackupPsqlOutput -PsqlPath $PsqlPath -HostName $HostName -Port $Port -User $User -Database $Database -Sql "SELECT schemaname || '|' || tablename FROM pg_catalog.pg_tables WHERE schemaname = 'public' ORDER BY tablename;" -Operation 'Inspección de tablas'
    if ($tableRows.Count -eq 0) { throw 'El esquema public no contiene tablas para respaldar.' }
    $countSelects = New-Object 'System.Collections.Generic.List[string]'
    foreach ($table in $tableRows) {
        $parts = $table.Split('|')
        if ($parts.Count -ne 2 -or $parts[0] -ne 'public' -or $parts[1] -notmatch '^[A-Za-z_][A-Za-z0-9_$]*$') { throw 'El esquema contiene un nombre de tabla no aceptado para el conteo.' }
        $quotedTable = '"public"."' + $parts[1].Replace('"', '""') + '"'
        $literalName = ('public.' + $parts[1]).Replace("'", "''")
        $countSelects.Add("SELECT '$literalName'::text AS table_name, count(*)::bigint AS row_count, COALESCE(bit_xor(hashtextextended(to_jsonb(row_data)::text, 0)), 0)::text AS content_xor, COALESCE(sum(hashtextextended(to_jsonb(row_data)::text, 1)::numeric), 0)::text AS content_sum FROM $quotedTable AS row_data")
    }
    $countSql = "SET TIME ZONE 'UTC'; SET DateStyle TO 'ISO, YMD'; SELECT table_name || '|' || row_count || '|' || content_xor || '|' || content_sum FROM (" + [string]::Join(' UNION ALL ', $countSelects.ToArray()) + ') AS counts ORDER BY table_name;'
    $countRows = Get-BackupPsqlOutput -PsqlPath $PsqlPath -HostName $HostName -Port $Port -User $User -Database $Database -Sql $countSql -Operation 'Conteo y huella de contenido de tablas'
    $rowCounts = New-Object 'System.Collections.Generic.List[object]'
    foreach ($row in $countRows) {
        $parts = $row.Split('|')
        if ($parts.Count -ne 4 -or $parts[1] -notmatch '^\d+$' -or $parts[2] -notmatch '^-?\d+$' -or $parts[3] -notmatch '^-?\d+$') {
            throw 'PostgreSQL devolvió un conteo o huella de contenido inválidos.'
        }
        $rowCounts.Add([pscustomobject]@{ table = $parts[0]; rows = [long]$parts[1]; contentFingerprint = ($parts[2] + '|' + $parts[3]) })
    }
    $imageRows = Get-BackupPsqlOutput -PsqlPath $PsqlPath -HostName $HostName -Port $Port -User $User -Database $Database -Sql 'SELECT image_filename FROM public.beer_product WHERE image_filename IS NOT NULL ORDER BY image_filename;' -Operation 'Verificación de referencias de fotografías'
    foreach ($image in $imageRows) {
        if ($image -notmatch '^[0-9a-f]{64}\.(png|jpg)$') { throw 'La base contiene una referencia de fotografía no válida.' }
    }
    return [pscustomobject]@{
        databaseName = $fields[0]
        serverAddress = $fields[1]
        serverPort = [int]$fields[2]
        serverVersion = ('{0}.{1}' -f $serverMajor, $serverMinor)
        serverMajor = $serverMajor
        schemaVersions = @($versions)
        rowCounts = @($rowCounts.ToArray())
        referencedProductImages = @($imageRows)
    }
}

function New-BackupFileRecord {
    param([string]$Path, [string]$RelativePath, [string]$Kind)
    $info = Get-Item -LiteralPath $Path -Force -ErrorAction Stop
    return [pscustomobject]@{
        path = $RelativePath.Replace([System.IO.Path]::DirectorySeparatorChar, '/').Replace([System.IO.Path]::AltDirectorySeparatorChar, '/')
        sizeBytes = [long]$info.Length
        sha256 = Get-BackupSha256 -Path $Path
        kind = $Kind
    }
}

function Get-BackupSourceSignatures {
    param([object[]]$ImageFiles, [object[]]$ReportFiles)
    $signatures = @{}
    foreach ($file in $ImageFiles) {
        $key = 'product-images/' + $file.RelativePath
        $info = Get-Item -LiteralPath $file.FullName -Force -ErrorAction Stop
        $signatures[$key] = ('{0}|{1}' -f [long]$info.Length, (Get-BackupSha256 -Path $file.FullName))
    }
    foreach ($file in $ReportFiles) {
        $key = 'reports/' + $file.RelativePath
        $info = Get-Item -LiteralPath $file.FullName -Force -ErrorAction Stop
        $signatures[$key] = ('{0}|{1}' -f [long]$info.Length, (Get-BackupSha256 -Path $file.FullName))
    }
    return $signatures
}

function New-LaExclusivaBackupBundle {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory)][string]$DatabaseName,
        [Parameter(Mandatory)][string]$DatabaseUser,
        [string]$HostName = 'localhost',
        [ValidateRange(1,65535)][int]$Port = 5432,
        [Parameter(Mandatory)][string]$DestinationRoot,
        [string]$ImagesDirectory = (Get-BackupDefaultImagesDirectory),
        [string]$ReportsDirectory = (Get-BackupDefaultReportsDirectory),
        [Parameter(Mandatory)][string]$ConfirmDatabaseName,
        [switch]$MaintenanceWindowConfirmed,
        [string]$PsqlPath,
        [string]$PgDumpPath,
        [string]$PgRestorePath
    )
    $databasePattern = '^[A-Za-z0-9_][A-Za-z0-9_.-]{0,62}$'
    if ($DatabaseName -notmatch $databasePattern -or $DatabaseUser -notmatch '^[A-Za-z0-9_.-]{1,63}$') { throw 'El nombre de base o usuario no tiene un formato seguro.' }
    if (-not $ConfirmDatabaseName.Equals($DatabaseName, [System.StringComparison]::Ordinal)) { throw 'La confirmación debe coincidir exactamente con el nombre de base indicado.' }
    if (-not $MaintenanceWindowConfirmed) { throw 'Confirma que la aplicación está cerrada y que existe una ventana de mantenimiento.' }
    if ($HostName -notin @('localhost', '127.0.0.1')) { throw 'Solo se permite un destino local explícito: localhost o 127.0.0.1.' }
    $repoRoot = Get-BackupRepositoryRoot
    Assert-BackupPathOutsideRepository -Path $DestinationRoot -RepositoryRoot $repoRoot
    Assert-BackupPathOutsideRepository -Path $ImagesDirectory -RepositoryRoot $repoRoot
    Assert-BackupPathOutsideRepository -Path $ReportsDirectory -RepositoryRoot $repoRoot
    Assert-BackupPathsDisjoint -Paths @($DestinationRoot, $ImagesDirectory, $ReportsDirectory)
    Assert-BackupNoReparsePoint -Path $DestinationRoot
    Assert-BackupNoReparsePoint -Path $ImagesDirectory
    Assert-BackupNoReparsePoint -Path $ReportsDirectory
    if (-not (Test-Path -LiteralPath $ImagesDirectory -PathType Container)) { throw 'No existe el directorio de fotografías configurado.' }
    if (-not (Test-Path -LiteralPath $ReportsDirectory -PathType Container)) { throw 'No existe el directorio de reportes configurado.' }
    if ((Test-Path -LiteralPath $DestinationRoot) -and -not (Test-Path -LiteralPath $DestinationRoot -PathType Container)) { throw 'La ruta de destino existe y no es un directorio.' }
    $destinationParent = Split-Path -Path ([System.IO.Path]::GetFullPath($DestinationRoot)) -Parent
    while (-not [string]::IsNullOrWhiteSpace($destinationParent)) {
        if (Test-Path -LiteralPath $destinationParent) {
            if (-not (Test-Path -LiteralPath $destinationParent -PathType Container)) { throw 'La ruta padre del destino no es un directorio.' }
            break
        }
        $nextParent = Split-Path -Path $destinationParent -Parent
        if ($nextParent -eq $destinationParent) { break }
        $destinationParent = $nextParent
    }

    $psql = Resolve-BackupTool -Name 'psql' -Path $PsqlPath
    $pgDump = Resolve-BackupTool -Name 'pg_dump' -Path $PgDumpPath
    $pgRestore = Resolve-BackupTool -Name 'pg_restore' -Path $PgRestorePath
    $psqlVersion = Get-BackupToolVersion -Path $psql -Name 'psql'
    $dumpVersion = Get-BackupToolVersion -Path $pgDump -Name 'pg_dump'
    $restoreVersion = Get-BackupToolVersion -Path $pgRestore -Name 'pg_restore'
    $before = Get-BackupDatabaseSnapshot -PsqlPath $psql -HostName $HostName -Port $Port -User $DatabaseUser -Database $DatabaseName
    if ($before.serverMajor -ne $dumpVersion.Major -or $before.serverMajor -ne $restoreVersion.Major -or $before.serverMajor -ne $psqlVersion.Major) {
        throw 'Las herramientas cliente deben coincidir con la versión mayor del servidor PostgreSQL.'
    }
    $imageFiles = @(Get-BackupSafeFiles -Directory $ImagesDirectory -Kind 'product-image')
    $reportFiles = @(Get-BackupSafeFiles -Directory $ReportsDirectory -Kind 'report')
    $sourceSignatures = Get-BackupSourceSignatures -ImageFiles $imageFiles -ReportFiles $reportFiles
    $imageSet = @{}
    foreach ($file in $imageFiles) {
        $expected = [System.IO.Path]::GetFileNameWithoutExtension($file.Name)
        if ((Get-BackupSha256 -Path $file.FullName) -ne $expected) { throw 'Una fotografía no coincide con su nombre SHA-256.' }
        $imageSet[$file.Name] = $true
    }
    foreach ($reference in $before.referencedProductImages) {
        if (-not $imageSet.ContainsKey($reference)) { throw 'La base referencia una fotografía que falta en el almacén local.' }
    }
    foreach ($file in $reportFiles) {
        $stream = [System.IO.File]::OpenRead($file.FullName)
        try {
            $signature = New-Object byte[] 5
            $read = $stream.Read($signature, 0, 5)
            if ($read -ne 5 -or [System.Text.Encoding]::ASCII.GetString($signature) -ne '%PDF-') { throw 'La carpeta de reportes contiene un PDF inválido.' }
        } finally { $stream.Dispose() }
    }

    if (-not (Test-Path -LiteralPath $DestinationRoot -PathType Container)) {
        New-Item -ItemType Directory -Path $DestinationRoot -Force -ErrorAction Stop | Out-Null
    }
    Assert-BackupNoReparsePoint -Path $DestinationRoot
    $timestamp = [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssZ')
    $id = [Guid]::NewGuid().ToString('N')
    $staging = Join-Path $DestinationRoot ('.partial-' + $id)
    $final = Join-Path $DestinationRoot ('backup-' + $timestamp + '-' + $id.Substring(0,12))
    if ((Test-Path -LiteralPath $staging) -or (Test-Path -LiteralPath $final)) { throw 'Colisión al reservar una carpeta nueva de respaldo.' }
    New-Item -ItemType Directory -Path $staging -ErrorAction Stop | Out-Null
    $completed = $false
    try {
        $imageTarget = Join-Path $staging 'product-images'
        $reportTarget = Join-Path $staging 'reports'
        New-Item -ItemType Directory -Path $imageTarget -ErrorAction Stop | Out-Null
        New-Item -ItemType Directory -Path $reportTarget -ErrorAction Stop | Out-Null
        foreach ($file in $imageFiles) {
            $destination = Join-Path $imageTarget $file.RelativePath.Replace('/', [System.IO.Path]::DirectorySeparatorChar)
            $parent = Split-Path -Path $destination -Parent
            if (-not (Test-Path -LiteralPath $parent -PathType Container)) { New-Item -ItemType Directory -Path $parent -Force -ErrorAction Stop | Out-Null }
            [System.IO.File]::Copy($file.FullName, $destination, $false)
            $copyInfo = Get-Item -LiteralPath $destination -Force -ErrorAction Stop
            if (('{0}|{1}' -f [long]$copyInfo.Length, (Get-BackupSha256 -Path $destination)) -cne $sourceSignatures['product-images/' + $file.RelativePath]) { throw 'Una fotografía cambió mientras se copiaba al paquete.' }
        }
        foreach ($file in $reportFiles) {
            $destination = Join-Path $reportTarget $file.RelativePath.Replace('/', [System.IO.Path]::DirectorySeparatorChar)
            $parent = Split-Path -Path $destination -Parent
            if (-not (Test-Path -LiteralPath $parent -PathType Container)) { New-Item -ItemType Directory -Path $parent -Force -ErrorAction Stop | Out-Null }
            [System.IO.File]::Copy($file.FullName, $destination, $false)
            $copyInfo = Get-Item -LiteralPath $destination -Force -ErrorAction Stop
            if (('{0}|{1}' -f [long]$copyInfo.Length, (Get-BackupSha256 -Path $destination)) -cne $sourceSignatures['reports/' + $file.RelativePath]) { throw 'Un PDF cambió mientras se copiaba al paquete.' }
        }
        $dumpPath = Join-Path $staging 'database.dump'
        $dumpArgs = @('-Fc', '--serializable-deferrable', '--no-password', '--host', $HostName, '--port', [string]$Port,
            '--username', $DatabaseUser, '--dbname', $DatabaseName, '--file', $dumpPath)
        [void](Invoke-BackupCheckedCommand -FilePath $pgDump -ArgumentList $dumpArgs -Operation 'Creación del volcado PostgreSQL')
        if (-not (Test-Path -LiteralPath $dumpPath -PathType Leaf) -or (Get-Item -LiteralPath $dumpPath).Length -le 0) { throw 'pg_dump no produjo un archivo de respaldo.' }
        $list = Invoke-BackupCheckedCommand -FilePath $pgRestore -ArgumentList @('--list', $dumpPath) -Operation 'Inspección del volcado PostgreSQL'
        if ([string]::IsNullOrWhiteSpace($list)) { throw 'pg_restore no identificó contenido en el volcado.' }
        $after = Get-BackupDatabaseSnapshot -PsqlPath $psql -HostName $HostName -Port $Port -User $DatabaseUser -Database $DatabaseName
        $imageFilesAfter = @(Get-BackupSafeFiles -Directory $ImagesDirectory -Kind 'product-image')
        $reportFilesAfter = @(Get-BackupSafeFiles -Directory $ReportsDirectory -Kind 'report')
        $afterSignatures = Get-BackupSourceSignatures -ImageFiles $imageFilesAfter -ReportFiles $reportFilesAfter
        if ((ConvertTo-Json -InputObject $sourceSignatures -Compress -Depth 10) -cne (ConvertTo-Json -InputObject $afterSignatures -Compress -Depth 10)) { throw 'Los archivos locales cambiaron durante el respaldo; el paquete parcial se descartará.' }
        $beforeJson = ConvertTo-Json -InputObject ([pscustomobject]@{ schema = $before.schemaVersions; rows = $before.rowCounts; images = $before.referencedProductImages }) -Depth 20 -Compress
        $afterJson = ConvertTo-Json -InputObject ([pscustomobject]@{ schema = $after.schemaVersions; rows = $after.rowCounts; images = $after.referencedProductImages }) -Depth 20 -Compress
        if ($beforeJson -cne $afterJson) { throw 'La base cambió durante la operación; el paquete parcial se descartará y se debe repetir en una ventana estable.' }

        $records = New-Object 'System.Collections.Generic.List[object]'
        $records.Add((New-BackupFileRecord -Path $dumpPath -RelativePath 'database.dump' -Kind 'postgres-custom'))
        foreach ($file in $imageFiles) {
            $relative = 'product-images/' + $file.RelativePath
            $copyPath = Join-Path $imageTarget $file.RelativePath.Replace('/', [System.IO.Path]::DirectorySeparatorChar)
            $records.Add((New-BackupFileRecord -Path $copyPath -RelativePath $relative -Kind 'product-image'))
        }
        foreach ($file in $reportFiles) {
            $relative = 'reports/' + $file.RelativePath
            $copyPath = Join-Path $reportTarget $file.RelativePath.Replace('/', [System.IO.Path]::DirectorySeparatorChar)
            $records.Add((New-BackupFileRecord -Path $copyPath -RelativePath $relative -Kind 'report'))
        }
        $manifest = [ordered]@{
            format = 'LaExclusivaBackup'
            manifestVersion = 1
            backupId = $id
            createdAtUtc = [DateTime]::UtcNow.ToString('o')
            database = [ordered]@{ name = $DatabaseName; host = $HostName; port = $Port; serverVersion = $before.serverVersion; contentFingerprintAlgorithm = 'pg-hashtextextended-xor-sum-v1' }
            software = [ordered]@{
                backupScriptVersion = '1.0'
                powerShellVersion = [string]$PSVersionTable.PSVersion
                psqlVersion = $psqlVersion.Text
                pgDumpVersion = $dumpVersion.Text
                pgRestoreVersion = $restoreVersion.Text
            }
            schemaVersions = @($before.schemaVersions)
            tableRowCounts = @($before.rowCounts)
            referencedProductImages = @($before.referencedProductImages)
            files = @($records.ToArray())
        }
        $manifestJson = ConvertTo-Json -InputObject $manifest -Depth 30
        $utf8 = New-Object System.Text.UTF8Encoding($false)
        [System.IO.File]::WriteAllText((Join-Path $staging 'manifest.json'), $manifestJson, $utf8)
        if (Test-Path -LiteralPath $final) { throw 'El destino final ya existe; no se sobrescriben respaldos.' }
        [System.IO.Directory]::Move($staging, $final)
        $completed = $true
        return [pscustomobject]@{ Status = 'VALIDO'; BackupPath = $final; FileCount = $records.Count; CreatedAtUtc = $manifest.createdAtUtc }
    } finally {
        if (-not $completed -and (Test-Path -LiteralPath $staging -PathType Container)) {
            Remove-Item -LiteralPath $staging -Recurse -Force -ErrorAction SilentlyContinue
        }
    }
}
Export-ModuleMember -Function Set-BackupNativeCommandOverride,Get-BackupRepositoryRoot,Test-BackupPathWithin,Assert-BackupPathOutsideRepository,ConvertTo-BackupRelativePath,New-LaExclusivaBackupBundle,Test-LaExclusivaBackupBundle,Invoke-LaExclusivaRestoreLab,Get-LaExclusivaOperationalReadiness,Resolve-BackupDockerEngine,Invoke-BackupDockerNativeCommand,Invoke-BackupDockerCheckedCommand
