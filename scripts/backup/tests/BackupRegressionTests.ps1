[CmdletBinding()]
param()
$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot '..\OperationalBackup.psm1') -Force -ErrorAction Stop
$script:TestRoot = Join-Path ([System.IO.Path]::GetTempPath()) ('laexclusiva-backup-tests-' + [Guid]::NewGuid().ToString('N'))
$script:RepoRoot = Get-BackupRepositoryRoot
Assert-BackupPathOutsideRepository -Path $script:TestRoot -RepositoryRoot $script:RepoRoot
New-Item -ItemType Directory -Path $script:TestRoot -ErrorAction Stop | Out-Null
$script:PassCount = 0
$script:FailCount = 0
$script:State = @{
    Schema = @('V001','V004','V002','V100','V101','V102','V103','V104','V105','V106','V107','V108','V109','V110','V111','V112','V113','V114','V115','V116')
    Tables = @('beer_product','customer','sale')
    Images = @()
    RowCount = 1
    PsqlCalls = 0
    FailDump = $false
    FailRestore = $false
    ExistingLabDatabase = '0'
    RestoredFingerprint = '0|0'
    DumpCalls = 0
    RestoreCalls = 0
    CreatedDatabases = 0
    StopCalls = 0
    DockerCalls = @()
}
$script:ImagesDirectory = Join-Path $script:TestRoot 'source-images'
$script:ReportsDirectory = Join-Path $script:TestRoot 'source-reports'
$script:DestinationRoot = Join-Path $script:TestRoot 'bundles'
$script:ToolDirectory = Join-Path $script:TestRoot 'tools'
New-Item -ItemType Directory -Path $script:ImagesDirectory,$script:ReportsDirectory,$script:ToolDirectory -ErrorAction Stop | Out-Null
$png = [Convert]::FromBase64String('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+/jWYAAAAASUVORK5CYII=')
$memory = New-Object System.IO.MemoryStream(,$png)
try { $imageHash = (Get-FileHash -InputStream $memory -Algorithm SHA256).Hash.ToLowerInvariant() } finally { $memory.Dispose() }
$imageName = $imageHash + '.png'
[System.IO.File]::WriteAllBytes((Join-Path $script:ImagesDirectory $imageName), $png)
$script:State.Images = @($imageName)
$pdfBytes = [System.Text.Encoding]::ASCII.GetBytes('%PDF-1.4')
[System.IO.File]::WriteAllBytes((Join-Path $script:ReportsDirectory 'fixture.pdf'), $pdfBytes)
$script:FakeTools = @{}
foreach ($name in @('psql','pg_dump','pg_restore','docker')) {
    $path = Join-Path $script:ToolDirectory ($name + '.exe')
    [System.IO.File]::WriteAllBytes($path, [byte[]]@())
    $script:FakeTools[$name] = $path
}

function Assert-True {
    param([bool]$Condition, [string]$Message)
    if (-not $Condition) { throw $Message }
}
function Assert-Equal {
    param([object]$Actual, [object]$Expected, [string]$Message)
    if ($Actual -cne $Expected) { throw ('{0}; esperado "{1}", recibido "{2}".' -f $Message,$Expected,$Actual) }
}
function Assert-Throws {
    param([scriptblock]$Action, [string]$Message)
    $thrown = $false
    try { & $Action } catch { $thrown = $true }
    if (-not $thrown) { throw $Message }
}
function Invoke-Case {
    param([string]$Name, [scriptblock]$Body)
    try {
        & $Body
        $script:PassCount++
        Write-Output ('APROBADA: {0}' -f $Name)
    } catch {
        $script:FailCount++
        Write-Output ('FALLÓ: {0}: {1}' -f $Name,$_.Exception.Message)
    }
}
function Reset-FakeState {
    $script:State.PsqlCalls = 0
    $script:State.FailDump = $false
    $script:State.FailRestore = $false
    $script:State.ExistingLabDatabase = '0'
    $script:State.RestoredFingerprint = '0|0'
    $script:State.DumpCalls = 0
    $script:State.RestoreCalls = 0
    $script:State.CreatedDatabases = 0
    $script:State.StopCalls = 0
    $script:State.DockerCalls = @()
}
$runner = {
    param([string]$FilePath, [string[]]$ArgumentList)
    function New-FakeNativeResult {
        param([int]$ExitCode = 0, [string]$Output = '')
        return [pscustomobject]@{ ExitCode = $ExitCode; Output = $Output }
    }
    $toolName = [System.IO.Path]::GetFileName($FilePath).ToLowerInvariant()
    if ($toolName -eq 'psql.exe') {
        if ($ArgumentList -contains '--version') { return New-FakeNativeResult -Output 'psql (PostgreSQL) 18.6' }
        $script:State.PsqlCalls++
        $sql = [string]$ArgumentList[-1]
        if ($sql -match 'current_database\(\)') { return New-FakeNativeResult -Output 'la_exclusiva_test|127.0.0.1|5432|180006' }
        if ($sql -match 'SELECT version FROM public\.schema_migration') { return New-FakeNativeResult -Output ($script:State.Schema -join [Environment]::NewLine) }
        if ($sql -match 'pg_catalog\.pg_tables') { return New-FakeNativeResult -Output (($script:State.Tables | ForEach-Object { 'public|' + $_ }) -join [Environment]::NewLine) }
        if ($sql -match 'SELECT table_name') { return New-FakeNativeResult -Output (($script:State.Tables | Sort-Object | ForEach-Object { 'public.' + $_ + '|' + $script:State.RowCount + '|0|0' }) -join [Environment]::NewLine) }
        if ($sql -match 'SELECT image_filename') { return New-FakeNativeResult -Output ($script:State.Images -join [Environment]::NewLine) }
        return New-FakeNativeResult
    }
    if ($toolName -eq 'pg_dump.exe') {
        if ($ArgumentList -contains '--version') { return New-FakeNativeResult -Output 'pg_dump (PostgreSQL) 18.6' }
        $script:State.DumpCalls++
        $fileIndex = [Array]::IndexOf($ArgumentList,'--file')
        if ($fileIndex -lt 0) { return New-FakeNativeResult -ExitCode 2 }
        [System.IO.File]::WriteAllBytes([string]$ArgumentList[$fileIndex + 1], [byte[]](0x50,0x47,0x44,0x4D,0x50,0x01,0x02,0x03))
        if ($script:State.FailDump) { return New-FakeNativeResult -ExitCode 1 -Output 'simulated failure' }
        return New-FakeNativeResult
    }
    if ($toolName -eq 'pg_restore.exe') {
        if ($ArgumentList -contains '--version') { return New-FakeNativeResult -Output 'pg_restore (PostgreSQL) 18.6' }
        if ($ArgumentList -contains '--list') { return New-FakeNativeResult -Output 'Archive created at fixture; TOC Entries: 3' }
        return New-FakeNativeResult
    }
    if ($toolName -eq 'docker.exe') {
        $script:State.DockerCalls += ,@($ArgumentList)
        if ($ArgumentList[0] -eq 'info') { return New-FakeNativeResult -Output '27.0.1' }
        if ($ArgumentList[0] -eq 'image' -and $ArgumentList[1] -eq 'inspect') { return New-FakeNativeResult -Output 'sha256:fixture' }
        if ($ArgumentList[0] -eq 'run') { return New-FakeNativeResult -Output 'fixture-container-id' }
        if ($ArgumentList[0] -eq 'stop') { $script:State.StopCalls++; return New-FakeNativeResult -Output 'stopped' }
        if ($ArgumentList[0] -eq 'cp') { return New-FakeNativeResult }
        if ($ArgumentList[0] -eq 'exec') {
            $command = [string]$ArgumentList[2]
            if ($command -eq 'pg_isready') { return New-FakeNativeResult -Output 'accepting connections' }
            if ($command -eq 'createdb') { $script:State.CreatedDatabases++; return New-FakeNativeResult }
            if ($command -eq 'pg_restore' -and $ArgumentList -contains '--list') { return New-FakeNativeResult -Output 'Archive created at fixture; TOC Entries: 3' }
            if ($command -eq 'pg_restore') {
                $script:State.RestoreCalls++
                if ($script:State.FailRestore) { return New-FakeNativeResult -ExitCode 1 }
                return New-FakeNativeResult
            }
            if ($command -eq 'psql') {
                $sqlIndex = [Array]::IndexOf($ArgumentList,'-c')
                $sql = if ($sqlIndex -ge 0) { [string]$ArgumentList[$sqlIndex + 1] } else { '' }
                if ($sql -match 'pg_catalog\.pg_database') { return New-FakeNativeResult -Output $script:State.ExistingLabDatabase }
                if ($sql -match 'SELECT version FROM public\.schema_migration') { return New-FakeNativeResult -Output ($script:State.Schema -join [Environment]::NewLine) }
                if ($sql -match 'SELECT image_filename') { return New-FakeNativeResult -Output ($script:State.Images -join [Environment]::NewLine) }
                if ($sql -match 'SELECT count\(\*\)::text') { return New-FakeNativeResult -Output ([string]$script:State.RowCount + '|' + $script:State.RestoredFingerprint) }
                return New-FakeNativeResult
            }
        }
    }
    return New-FakeNativeResult
}.GetNewClosure()
Set-BackupNativeCommandOverride -CommandRunner $runner

function New-FakeBundle {
    return New-LaExclusivaBackupBundle -DatabaseName 'la_exclusiva_test' -DatabaseUser 'postgres' -HostName 'localhost' -Port 5432 -DestinationRoot $script:DestinationRoot -ImagesDirectory $script:ImagesDirectory -ReportsDirectory $script:ReportsDirectory -ConfirmDatabaseName 'la_exclusiva_test' -MaintenanceWindowConfirmed -PsqlPath $script:FakeTools.psql -PgDumpPath $script:FakeTools.pg_dump -PgRestorePath $script:FakeTools.pg_restore
}
function Copy-FakeBundle {
    param([string]$Source, [string]$Name)
    $destination = Join-Path $script:TestRoot $Name
    Copy-Item -LiteralPath $Source -Destination $destination -Recurse -ErrorAction Stop
    return $destination
}
function Get-TreeSignature {
    param([string]$Path)
    $all = New-Object 'System.Collections.Generic.List[string]'
    $root = [System.IO.Path]::GetFullPath($Path)
    $pending = New-Object 'System.Collections.Generic.Stack[string]'
    $pending.Push($root)
    while ($pending.Count -gt 0) {
        $dir = $pending.Pop()
        foreach ($item in Get-ChildItem -LiteralPath $dir -Force) {
            if ($item.PSIsContainer) { $pending.Push($item.FullName); continue }
            $relative = $item.FullName.Substring($root.TrimEnd('\','/').Length).TrimStart('\','/')
            $all.Add($relative + '|' + $item.Length + '|' + (Get-FileHash -LiteralPath $item.FullName -Algorithm SHA256).Hash.ToLowerInvariant())
        }
    }
    return ($all.ToArray() | Sort-Object) -join [Environment]::NewLine
}

try {
    $bundle = New-FakeBundle
    Invoke-Case 'paquete completo con manifiesto, hash y volcado custom' {
        Assert-Equal $bundle.Status 'VALIDO' 'El respaldo debe completarse'
        $check = Test-LaExclusivaBackupBundle -BackupPath $bundle.BackupPath -PgRestorePath $script:FakeTools.pg_restore
        Assert-Equal $check.Status 'VALIDO' 'El verificador debe aceptar el paquete'
        Assert-Equal $check.Manifest.schemaVersions[-1] 'V116' 'El manifiesto registra V116'
        Assert-Equal $check.Manifest.files.Count 3 'Incluye volcado, foto y PDF'
        $script:ValidManifest = $check.Manifest
        $json = Get-Content -LiteralPath (Join-Path $bundle.BackupPath 'manifest.json') -Raw
        Assert-True (-not $json.Contains('password')) 'El manifiesto no incluye contraseña'
        Assert-BackupPathOutsideRepository -Path $bundle.BackupPath -RepositoryRoot $script:RepoRoot
    }
    Invoke-Case 'paquete anterior a V116 queda incompleto para el esquema actual' {
        $copy = Copy-FakeBundle $bundle.BackupPath 'missing-v116'
        $manifestPath = Join-Path $copy 'manifest.json'
        $manifest = Get-Content -LiteralPath $manifestPath -Raw | ConvertFrom-Json
        $manifest.schemaVersions = @($manifest.schemaVersions | Where-Object { $_ -ne 'V116' })
        $manifest | ConvertTo-Json -Depth 30 | Set-Content -LiteralPath $manifestPath -Encoding utf8
        $result = Test-LaExclusivaBackupBundle -BackupPath $copy -PgRestorePath $script:FakeTools.pg_restore
        Assert-Equal $result.Status 'INCOMPLETO' 'El esquema V115 no se presenta como el esquema vigente V116'
    }
    Invoke-Case 'imagen faltante produce respaldo incompleto' {
        $copy = Copy-FakeBundle $bundle.BackupPath 'missing-image'
        $entry = $script:ValidManifest.files | Where-Object { $_.kind -eq 'product-image' } | Select-Object -First 1
        Remove-Item -LiteralPath (Join-Path $copy ($entry.path.Replace('/',[System.IO.Path]::DirectorySeparatorChar)))
        $result = Test-LaExclusivaBackupBundle -BackupPath $copy -PgRestorePath $script:FakeTools.pg_restore
        Assert-Equal $result.Status 'INCOMPLETO' 'La foto faltante no se acepta'
    }
    Invoke-Case 'PDF modificado produce respaldo corrupto' {
        $copy = Copy-FakeBundle $bundle.BackupPath 'modified-pdf'
        [System.IO.File]::AppendAllText((Join-Path $copy 'reports\fixture.pdf'),'changed')
        $result = Test-LaExclusivaBackupBundle -BackupPath $copy -PgRestorePath $script:FakeTools.pg_restore
        Assert-Equal $result.Status 'CORRUPTO' 'El cambio se detecta por SHA-256'
    }
    Invoke-Case 'volcado PostgreSQL corrupto produce respaldo corrupto' {
        $copy = Copy-FakeBundle $bundle.BackupPath 'corrupt-dump'
        [System.IO.File]::WriteAllBytes((Join-Path $copy 'database.dump'),[byte[]](0x00,0x01))
        $result = Test-LaExclusivaBackupBundle -BackupPath $copy -PgRestorePath $script:FakeTools.pg_restore
        Assert-Equal $result.Status 'CORRUPTO' 'El cambio se detecta por SHA-256'
    }
    Invoke-Case 'SHA-256 incorrecto en manifiesto se rechaza' {
        $copy = Copy-FakeBundle $bundle.BackupPath 'wrong-hash'
        $manifestPath = Join-Path $copy 'manifest.json'
        $manifest = Get-Content -LiteralPath $manifestPath -Raw | ConvertFrom-Json
        $manifest.files[0].sha256 = ('0' * 64)
        $manifest | ConvertTo-Json -Depth 30 | Set-Content -LiteralPath $manifestPath -Encoding utf8
        $result = Test-LaExclusivaBackupBundle -BackupPath $copy -PgRestorePath $script:FakeTools.pg_restore
        Assert-Equal $result.Status 'CORRUPTO' 'El SHA inválido no se acepta'
    }
    Invoke-Case 'manifiesto malformado se distingue como corrupto' {
        $copy = Copy-FakeBundle $bundle.BackupPath 'bad-manifest'
        Set-Content -LiteralPath (Join-Path $copy 'manifest.json') -Value '{' -Encoding utf8
        $result = Test-LaExclusivaBackupBundle -BackupPath $copy -PgRestorePath $script:FakeTools.pg_restore
        Assert-Equal $result.Status 'CORRUPTO' 'El JSON inválido no se acepta'
    }
    Invoke-Case 'manifiesto sin algoritmo de contenido verificable se rechaza' {
        $copy = Copy-FakeBundle $bundle.BackupPath 'missing-data-fingerprint'
        $path = Join-Path $copy 'manifest.json'
        $manifest = Get-Content -LiteralPath $path -Raw | ConvertFrom-Json
        $manifest.database.contentFingerprintAlgorithm = 'unknown'
        $manifest | ConvertTo-Json -Depth 30 | Set-Content -LiteralPath $path -Encoding UTF8
        $result = Test-LaExclusivaBackupBundle -BackupPath $copy -PgRestorePath $script:FakeTools.pg_restore
        Assert-Equal $result.Status 'CORRUPTO' 'La huella de filas debe estar identificada'
    }
    Invoke-Case 'ruta que sale del respaldo se rechaza' {
        $copy = Copy-FakeBundle $bundle.BackupPath 'path-traversal'
        $manifestPath = Join-Path $copy 'manifest.json'
        $manifest = Get-Content -LiteralPath $manifestPath -Raw | ConvertFrom-Json
        $manifest.files[0].path = '../outside.dump'
        $manifest | ConvertTo-Json -Depth 30 | Set-Content -LiteralPath $manifestPath -Encoding utf8
        $result = Test-LaExclusivaBackupBundle -BackupPath $copy -PgRestorePath $script:FakeTools.pg_restore
        Assert-Equal $result.Status 'CORRUPTO' 'La ruta traversal no se acepta'
    }
    Invoke-Case 'archivo no declarado se rechaza' {
        $copy = Copy-FakeBundle $bundle.BackupPath 'unexpected-file'
        [System.IO.File]::WriteAllText((Join-Path $copy 'commercial.csv'),'synthetic')
        $result = Test-LaExclusivaBackupBundle -BackupPath $copy -PgRestorePath $script:FakeTools.pg_restore
        Assert-Equal $result.Status 'CORRUPTO' 'El archivo extra no se acepta'
    }
    Invoke-Case 'pg_restore ausente produce error de configuración' {
        $result = Test-LaExclusivaBackupBundle -BackupPath $bundle.BackupPath -PgRestorePath (Join-Path $script:ToolDirectory 'missing.exe')
        Assert-Equal $result.Status 'ERROR_CONFIGURACION' 'La herramienta faltante no se cuenta como éxito'
    }
    Invoke-Case 'verificaciones repetidas no modifican el respaldo' {
        $before = Get-TreeSignature $bundle.BackupPath
        $first = Test-LaExclusivaBackupBundle -BackupPath $bundle.BackupPath -PgRestorePath $script:FakeTools.pg_restore
        $second = Test-LaExclusivaBackupBundle -BackupPath $bundle.BackupPath -PgRestorePath $script:FakeTools.pg_restore
        $after = Get-TreeSignature $bundle.BackupPath
        Assert-Equal $first.Status 'VALIDO' 'Primera verificación'
        Assert-Equal $second.Status 'VALIDO' 'Segunda verificación'
        Assert-Equal $after $before 'La verificación debe ser de solo lectura'
    }

    Invoke-Case 'respaldo exige confirmación exacta, host local y ventana estable' {
        Reset-FakeState
        Assert-Throws { New-LaExclusivaBackupBundle -DatabaseName 'la_exclusiva_test' -DatabaseUser 'postgres' -DestinationRoot (Join-Path $script:TestRoot 'bad-confirm') -ImagesDirectory $script:ImagesDirectory -ReportsDirectory $script:ReportsDirectory -ConfirmDatabaseName 'otra' -MaintenanceWindowConfirmed -PsqlPath $script:FakeTools.psql -PgDumpPath $script:FakeTools.pg_dump -PgRestorePath $script:FakeTools.pg_restore } 'Debe rechazar confirmación incorrecta'
        Assert-Throws { New-LaExclusivaBackupBundle -DatabaseName 'la_exclusiva_test' -DatabaseUser 'postgres' -HostName 'db.example' -DestinationRoot (Join-Path $script:TestRoot 'bad-host') -ImagesDirectory $script:ImagesDirectory -ReportsDirectory $script:ReportsDirectory -ConfirmDatabaseName 'la_exclusiva_test' -MaintenanceWindowConfirmed -PsqlPath $script:FakeTools.psql -PgDumpPath $script:FakeTools.pg_dump -PgRestorePath $script:FakeTools.pg_restore } 'Debe rechazar host remoto'
        Assert-Throws { New-LaExclusivaBackupBundle -DatabaseName 'la_exclusiva_test' -DatabaseUser 'postgres' -DestinationRoot (Join-Path $script:TestRoot 'no-window') -ImagesDirectory $script:ImagesDirectory -ReportsDirectory $script:ReportsDirectory -ConfirmDatabaseName 'la_exclusiva_test' -PsqlPath $script:FakeTools.psql -PgDumpPath $script:FakeTools.pg_dump -PgRestorePath $script:FakeTools.pg_restore } 'Debe exigir ventana de mantenimiento'
        Assert-Equal $script:State.PsqlCalls 0 'Las precondiciones deben fallar antes de conectarse'
    }
    Invoke-Case 'destino dentro del repositorio y rutas traversal se rechazan' {
        Assert-Throws { Assert-BackupPathOutsideRepository -Path (Join-Path $script:RepoRoot 'target\backup') -RepositoryRoot $script:RepoRoot } 'No permite datos dentro del repositorio'
        Assert-Throws { ConvertTo-BackupRelativePath -BaseDirectory $bundle.BackupPath -RelativePath '../outside.dump' } 'No permite salir de la carpeta'
    }
    Invoke-Case 'destino de respaldo no puede solaparse con carpetas fuente' {
        Reset-FakeState
        Assert-Throws { New-LaExclusivaBackupBundle -DatabaseName 'la_exclusiva_test' -DatabaseUser 'postgres' -DestinationRoot (Join-Path $script:ImagesDirectory 'nested-backups') -ImagesDirectory $script:ImagesDirectory -ReportsDirectory $script:ReportsDirectory -ConfirmDatabaseName 'la_exclusiva_test' -MaintenanceWindowConfirmed -PsqlPath $script:FakeTools.psql -PgDumpPath $script:FakeTools.pg_dump -PgRestorePath $script:FakeTools.pg_restore } 'El destino no debe estar bajo la carpeta de imágenes'
        Assert-Equal $script:State.PsqlCalls 0 'Las rutas se validan antes de consultar PostgreSQL'
    }
    Invoke-Case 'directorio de destino inaccesible falla antes de consultar PostgreSQL' {
        Reset-FakeState
        $blocked = Join-Path $script:TestRoot 'parent-is-file'
        [System.IO.File]::WriteAllText($blocked,'fixture')
        $destination = Join-Path $blocked 'child'
        Assert-Throws { New-LaExclusivaBackupBundle -DatabaseName 'la_exclusiva_test' -DatabaseUser 'postgres' -DestinationRoot $destination -ImagesDirectory $script:ImagesDirectory -ReportsDirectory $script:ReportsDirectory -ConfirmDatabaseName 'la_exclusiva_test' -MaintenanceWindowConfirmed -PsqlPath $script:FakeTools.psql -PgDumpPath $script:FakeTools.pg_dump -PgRestorePath $script:FakeTools.pg_restore } 'Un padre que es archivo debe rechazarse'
        Assert-Equal $script:State.PsqlCalls 0 'El destino se valida antes de la conexión'
    }
    Invoke-Case 'herramientas PostgreSQL ausentes producen error de configuración' {
        Reset-FakeState
        Assert-Throws { New-LaExclusivaBackupBundle -DatabaseName 'la_exclusiva_test' -DatabaseUser 'postgres' -DestinationRoot (Join-Path $script:TestRoot 'missing-tool') -ImagesDirectory $script:ImagesDirectory -ReportsDirectory $script:ReportsDirectory -ConfirmDatabaseName 'la_exclusiva_test' -MaintenanceWindowConfirmed -PsqlPath $script:FakeTools.psql -PgDumpPath (Join-Path $script:ToolDirectory 'missing-pg_dump.exe') -PgRestorePath $script:FakeTools.pg_restore } 'pg_dump ausente debe detener el respaldo'
        Assert-Equal $script:State.PsqlCalls 0 'No consulta la base cuando faltan herramientas'
    }
    Invoke-Case 'fallo a mitad de pg_dump elimina la carpeta parcial' {
        Reset-FakeState
        $script:State.FailDump = $true
        $destination = Join-Path $script:TestRoot 'partial-failure'
        Assert-Throws { New-LaExclusivaBackupBundle -DatabaseName 'la_exclusiva_test' -DatabaseUser 'postgres' -DestinationRoot $destination -ImagesDirectory $script:ImagesDirectory -ReportsDirectory $script:ReportsDirectory -ConfirmDatabaseName 'la_exclusiva_test' -MaintenanceWindowConfirmed -PsqlPath $script:FakeTools.psql -PgDumpPath $script:FakeTools.pg_dump -PgRestorePath $script:FakeTools.pg_restore } 'El fallo de dump debe propagarse'
        Assert-True (Test-Path -LiteralPath $destination -PathType Container) 'El destino puede existir vacío'
        Assert-Equal @(Get-ChildItem -LiteralPath $destination -Force).Count 0 'No debe quedar carpeta parcial ni paquete válido'
    }
    Invoke-Case 'referencia a imagen faltante impide crear un respaldo' {
        Reset-FakeState
        $source = Join-Path $script:ImagesDirectory $script:State.Images[0]
        $saved = Join-Path $script:TestRoot 'held-image.png'
        Move-Item -LiteralPath $source -Destination $saved
        try {
            Assert-Throws { New-LaExclusivaBackupBundle -DatabaseName 'la_exclusiva_test' -DatabaseUser 'postgres' -DestinationRoot (Join-Path $script:TestRoot 'missing-source-image') -ImagesDirectory $script:ImagesDirectory -ReportsDirectory $script:ReportsDirectory -ConfirmDatabaseName 'la_exclusiva_test' -MaintenanceWindowConfirmed -PsqlPath $script:FakeTools.psql -PgDumpPath $script:FakeTools.pg_dump -PgRestorePath $script:FakeTools.pg_restore } 'No debe ocultar una foto referenciada faltante'
        } finally { Move-Item -LiteralPath $saved -Destination $source }
    }
    Invoke-Case 'imagen que no cumple firma o tamaño del almacén local se rechaza' {
        Reset-FakeState
        $invalidBytes = [System.Text.Encoding]::ASCII.GetBytes('not-an-image')
        $stream = New-Object System.IO.MemoryStream(,$invalidBytes)
        try { $invalidHash = (Get-FileHash -InputStream $stream -Algorithm SHA256).Hash.ToLowerInvariant() } finally { $stream.Dispose() }
        $invalidPath = Join-Path $script:ImagesDirectory ($invalidHash + '.png')
        [System.IO.File]::WriteAllBytes($invalidPath, $invalidBytes)
        try {
            Assert-Throws { New-LaExclusivaBackupBundle -DatabaseName 'la_exclusiva_test' -DatabaseUser 'postgres' -DestinationRoot (Join-Path $script:TestRoot 'invalid-image') -ImagesDirectory $script:ImagesDirectory -ReportsDirectory $script:ReportsDirectory -ConfirmDatabaseName 'la_exclusiva_test' -MaintenanceWindowConfirmed -PsqlPath $script:FakeTools.psql -PgDumpPath $script:FakeTools.pg_dump -PgRestorePath $script:FakeTools.pg_restore } 'La firma de imagen debe validarse'
        } finally { Remove-Item -LiteralPath $invalidPath -Force }
    }
    Invoke-Case 'restauración segura es simulable sin arrancar Docker' {
        $scriptPath = Join-Path $PSScriptRoot '..\New-LaExclusivaBackup.ps1'
        $pwshPath = (Get-Command pwsh -CommandType Application -ErrorAction Stop | Select-Object -First 1).Source
        $output = @(& $pwshPath -NoLogo -NoProfile -File $scriptPath -DatabaseName 'la_exclusiva_test' -ConfirmDatabaseName 'la_exclusiva_test' -MaintenanceWindowConfirmed -WhatIf 2>&1)
        Assert-Equal $LASTEXITCODE 0 'La simulación termina correctamente'
        Assert-True (($output -join ' ') -match 'no se conectó') 'La simulación declara que no se conectó'
    }
    Invoke-Case 'restauración correcta simulada verifica aislamiento y limpieza' {
        Reset-FakeState
        $script:State.ExistingLabDatabase = '0'
        $evidence = Join-Path $script:TestRoot 'restore-evidence-success.json'
        $result = Invoke-LaExclusivaRestoreLab -BackupPath $bundle.BackupPath -DockerPath $script:FakeTools.docker -EvidencePath $evidence -PostgresImage 'postgres:18-bookworm@sha256:194e55feb2597b1465dbee81cc9fd8d204566cd2eb42c8d22fd6c931a38781b1'
        Assert-Equal $result.Status 'APROBADA' ('La ruta de restauración simulada debe completar ' + ($result.Issues -join '; '))
        Assert-True $result.CleanupSucceeded 'El contenedor y los archivos temporales se limpiaron'
        Assert-True (Test-Path -LiteralPath $evidence -PathType Leaf) 'Se conserva evidencia sanitizada'
        Assert-Equal $script:State.CreatedDatabases 1 'Crea una base de laboratorio nueva'
        Assert-Equal $script:State.RestoreCalls 1 'Ejecuta una restauración'
        Assert-Equal $script:State.StopCalls 1 'Detiene el contenedor temporal'
        $runCall = @($script:State.DockerCalls | Where-Object { $_[0] -eq 'run' })[0]
        Assert-True ($runCall -contains '--network' -and $runCall -contains 'none') 'La red del clúster es none'
        Assert-True ($runCall -notcontains '-p' -and $runCall -notcontains '--publish') 'No publica puertos'
        $backupMounts = @($runCall | Where-Object { $_ -is [string] -and $_.EndsWith(':/backup-input:ro', [System.StringComparison]::Ordinal) })
        Assert-Equal $backupMounts.Count 1 'El paquete verificado se monta una sola vez y en solo lectura'
        Assert-True ($backupMounts[0].StartsWith([System.IO.Path]::GetFullPath($bundle.BackupPath), [System.StringComparison]::OrdinalIgnoreCase)) 'El laboratorio solo monta el paquete seleccionado'
        $archiveCopyCall = @($script:State.DockerCalls | Where-Object { $_[0] -eq 'exec' -and $_[2] -eq 'cp' })[0]
        Assert-True ($archiveCopyCall -contains '--' -and $archiveCopyCall -contains '/backup-input/database.dump' -and $archiveCopyCall -contains '/tmp/backup.dump') 'Solo el archivo PostgreSQL se copia al tmpfs temporal'
        $databaseClientCalls = @($script:State.DockerCalls | Where-Object {
            $_[0] -eq 'exec' -and ($_[2] -in @('psql','createdb') -or ($_[2] -eq 'pg_restore' -and $_ -contains '--single-transaction'))
        })
        Assert-True ($databaseClientCalls.Count -ge 5) 'Se consultan la base y tablas restauradas mediante el endpoint del laboratorio'
        foreach ($databaseClientCall in $databaseClientCalls) {
            $hostIndex = [Array]::IndexOf($databaseClientCall, '-h')
            $portIndex = [Array]::IndexOf($databaseClientCall, '-p')
            Assert-True ($hostIndex -ge 0 -and $hostIndex + 1 -lt $databaseClientCall.Count -and $databaseClientCall[$hostIndex + 1] -eq '127.0.0.1') 'El cliente PostgreSQL usa el host loopback del contenedor'
            Assert-True ($portIndex -ge 0 -and $portIndex + 1 -lt $databaseClientCall.Count -and $databaseClientCall[$portIndex + 1] -eq '55432') 'El cliente PostgreSQL usa el puerto aislado del contenedor'
        }
        $restoreCall = @($script:State.DockerCalls | Where-Object { $_ -contains '--single-transaction' })[0]
        foreach ($safe in @('--no-owner','--no-privileges','--exit-on-error','--single-transaction')) { Assert-True ($restoreCall -contains $safe) ('Falta opción segura ' + $safe) }
        foreach ($unsafe in @('--clean','--create','dropdb')) { Assert-True ($restoreCall -notcontains $unsafe) ('No debe usar opción destructiva ' + $unsafe) }
    }
    Invoke-Case 'la restauración se rechaza si una huella de filas no coincide' {
        Reset-FakeState
        $script:State.RestoredFingerprint = '1|0'
        $result = Invoke-LaExclusivaRestoreLab -BackupPath $bundle.BackupPath -DockerPath $script:FakeTools.docker -EvidencePath (Join-Path $script:TestRoot 'restore-evidence-row-mismatch.json') -PostgresImage 'postgres:18-bookworm@sha256:194e55feb2597b1465dbee81cc9fd8d204566cd2eb42c8d22fd6c931a38781b1'
        Assert-Equal $result.Status 'FALLIDA' 'Una huella de datos distinta no se cuenta como restauración correcta'
        Assert-True $result.CleanupSucceeded 'Se limpian recursos tras diferencia de contenido'
        Assert-Equal $script:State.StopCalls 1 'Se detiene el laboratorio propio'
    }
    Invoke-Case 'la evidencia no modifica el paquete verificado' {
        Reset-FakeState
        $before = Get-TreeSignature $bundle.BackupPath
        $result = Invoke-LaExclusivaRestoreLab -BackupPath $bundle.BackupPath -DockerPath $script:FakeTools.docker -EvidencePath (Join-Path $bundle.BackupPath 'restore-evidence.json') -PostgresImage 'postgres:18-bookworm@sha256:194e55feb2597b1465dbee81cc9fd8d204566cd2eb42c8d22fd6c931a38781b1'
        $after = Get-TreeSignature $bundle.BackupPath
        Assert-Equal $result.Status 'FALLIDA' 'La evidencia debe quedar fuera del paquete'
        Assert-Equal $after $before 'No se modifica el paquete validado'
        Assert-Equal $script:State.StopCalls 1 'Se detiene el laboratorio creado'
    }
    Invoke-Case 'base de restauración preexistente se rechaza sin crearla ni borrarla' {
        Reset-FakeState
        $script:State.ExistingLabDatabase = '1'
        $result = Invoke-LaExclusivaRestoreLab -BackupPath $bundle.BackupPath -DockerPath $script:FakeTools.docker -EvidencePath (Join-Path $script:TestRoot 'restore-evidence-existing.json') -LabDatabaseName 'la_exclusiva_restore_aaaaaaaaaaaa'
        Assert-Equal $result.Status 'FALLIDA' 'No declara éxito si el destino existe'
        Assert-Equal $script:State.CreatedDatabases 0 'No crea sobre una base existente'
        Assert-Equal $script:State.RestoreCalls 0 'No restaura sobre una base existente'
        Assert-Equal $script:State.StopCalls 1 'Limpia el contenedor que creó'
    }
    Invoke-Case 'fallo durante pg_restore detiene el laboratorio y conserva evidencia de fallo' {
        Reset-FakeState
        $script:State.FailRestore = $true
        $evidence = Join-Path $script:TestRoot 'restore-evidence-failure.json'
        $result = Invoke-LaExclusivaRestoreLab -BackupPath $bundle.BackupPath -DockerPath $script:FakeTools.docker -EvidencePath $evidence
        Assert-Equal $result.Status 'FALLIDA' 'No informa éxito ante error de restore'
        Assert-True $result.CleanupSucceeded 'Debe limpiar recursos tras el fallo'
        Assert-Equal $script:State.StopCalls 1 'Detiene el contenedor propio'
        $stored = Get-Content -LiteralPath $evidence -Raw | ConvertFrom-Json
        Assert-Equal $stored.status 'FALLIDA' 'La evidencia conserva el resultado fallido'
    }
    Invoke-Case 'Docker ausente deja restauración como no ejecutada' {
        Reset-FakeState
        $result = Invoke-LaExclusivaRestoreLab -BackupPath $bundle.BackupPath -DockerPath (Join-Path $script:ToolDirectory 'missing-docker.exe') -EvidencePath (Join-Path $script:TestRoot 'restore-evidence-skipped.json')
        Assert-Equal $result.Status 'NO_EJECUTADA' 'La ausencia de laboratorio no es una aprobación'
        Assert-Equal $script:State.DockerCalls.Count 0 'No se inventa un entorno'
    }
    Invoke-Case 'preparación no expone secretos ni ejecuta migraciones por omisión' {
        $envMap = @{ LAEXCLUSIVA_DB_URL = 'jdbc:postgresql://localhost:5432/la_exclusiva'; LAEXCLUSIVA_DB_USER = 'fixture-user'; LAEXCLUSIVA_DB_PASSWORD = 'never-print-this'; LAEXCLUSIVA_PRODUCT_IMAGES_DIR = $script:ImagesDirectory; LAEXCLUSIVA_REPORTS_DIR = $script:ReportsDirectory }
        $result = Get-LaExclusivaOperationalReadiness -Environment $envMap -ImagesDirectory $script:ImagesDirectory -ReportsDirectory $script:ReportsDirectory
        $json = ConvertTo-Json -InputObject $result -Depth 10
        Assert-True (-not $json.Contains('never-print-this')) 'El resultado no incluye la contraseña'
        $schema = $result.Checks | Where-Object { $_.requisito -eq 'Esquema requerido V116' }
        Assert-Equal $schema.estado 'PENDIENTE' 'Sin -InspectDatabase no se conecta ni migra'
    }
    Invoke-Case 'preparación rechaza modo memory en un equipo comercial' {
        $envMap = @{ LAEXCLUSIVA_PERSISTENCE_MODE = 'memory'; LAEXCLUSIVA_DB_URL = 'jdbc:postgresql://localhost:5432/la_exclusiva'; LAEXCLUSIVA_DB_USER = 'fixture-user'; LAEXCLUSIVA_DB_PASSWORD = 'never-print-this'; LAEXCLUSIVA_PRODUCT_IMAGES_DIR = $script:ImagesDirectory; LAEXCLUSIVA_REPORTS_DIR = $script:ReportsDirectory }
        $result = Get-LaExclusivaOperationalReadiness -Environment $envMap -ImagesDirectory $script:ImagesDirectory -ReportsDirectory $script:ReportsDirectory
        $configuration = $result.Checks | Where-Object { $_.requisito -eq 'Configuración PostgreSQL' }
        Assert-Equal $configuration.estado 'INCUMPLIDO' 'memory no es una configuración comercial válida'
        Assert-True (-not (ConvertTo-Json -InputObject $result -Depth 10).Contains('never-print-this')) 'El secreto sigue oculto'
    }
} finally {
    Set-BackupNativeCommandOverride -CommandRunner $null
    $tempRoot = [System.IO.Path]::GetFullPath([System.IO.Path]::GetTempPath())
    if (Test-Path -LiteralPath $script:TestRoot -PathType Container) {
        if ((Test-BackupPathWithin -Path $script:TestRoot -Root $tempRoot) -and (Split-Path $script:TestRoot -Leaf).StartsWith('laexclusiva-backup-tests-')) {
            Remove-Item -LiteralPath $script:TestRoot -Recurse -Force -ErrorAction Stop
        } else { throw 'La ruta de pruebas no pasó la validación de limpieza.' }
    }
}
Write-Output ('Resultado unitario: {0} aprobadas, {1} fallidas.' -f $script:PassCount,$script:FailCount)
if ($script:FailCount -gt 0) { exit 1 }
exit 0
