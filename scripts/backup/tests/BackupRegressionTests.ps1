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
$script:LocalDockerEndpoint = if ([Environment]::OSVersion.Platform -eq [PlatformID]::Win32NT) { 'npipe:////./pipe/docker_engine' } else { 'unix:///var/run/docker.sock' }
$script:OriginalDockerHost = [Environment]::GetEnvironmentVariable('DOCKER_HOST',[EnvironmentVariableTarget]::Process)
$script:OriginalDockerContext = [Environment]::GetEnvironmentVariable('DOCKER_CONTEXT',[EnvironmentVariableTarget]::Process)
[Environment]::SetEnvironmentVariable('DOCKER_HOST',$null,[EnvironmentVariableTarget]::Process)
[Environment]::SetEnvironmentVariable('DOCKER_CONTEXT',$null,[EnvironmentVariableTarget]::Process)
$script:State = @{
    Schema = @('V001','V004','V002','V100','V101','V102','V103','V104','V105','V106','V107','V108','V109','V110','V111','V112','V113','V114','V115','V116','V117','V118')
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
    DockerCalls = New-Object 'System.Collections.Generic.List[object]'
    DockerPinnedEnvironments = New-Object 'System.Collections.Generic.List[object]'
    DockerContextName = 'default'
    DockerEndpoint = $script:LocalDockerEndpoint
    DockerContextShowExitCode = 0
    DockerContextInspectExitCode = 0
    DockerInfoExitCode = 0
    DockerImageInspectExitCode = 0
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
    $script:State.DockerCalls.Clear()
    $script:State.DockerPinnedEnvironments.Clear()
    $script:State.DockerContextName = 'default'
    $script:State.DockerEndpoint = $script:LocalDockerEndpoint
    $script:State.DockerContextShowExitCode = 0
    $script:State.DockerContextInspectExitCode = 0
    $script:State.DockerInfoExitCode = 0
    $script:State.DockerImageInspectExitCode = 0
}
function Set-TestDockerEnvironment {
    param([AllowNull()][string]$DockerHost, [AllowNull()][string]$DockerContext)
    [Environment]::SetEnvironmentVariable('DOCKER_HOST',$DockerHost,[EnvironmentVariableTarget]::Process)
    [Environment]::SetEnvironmentVariable('DOCKER_CONTEXT',$DockerContext,[EnvironmentVariableTarget]::Process)
}
function Get-TestDockerRunCalls {
    return @($script:State.DockerCalls | Where-Object { $_.Arguments.Count -gt 2 -and $_.Arguments[0] -eq '--host' -and $_.Arguments[2] -eq 'run' })
}
function Get-TestDockerPinnedCalls {
    return @($script:State.DockerCalls | Where-Object { $_.Arguments.Count -gt 2 -and $_.Arguments[0] -eq '--host' })
}
function Assert-ValidatedDockerEngineRejected {
    param([Parameter(Mandatory)][string]$CaseName, [Parameter(Mandatory)][string]$Platform, [Parameter(Mandatory)][string]$Endpoint, [Parameter(Mandatory)][string]$HomeDirectory)
    Reset-FakeState
    $engine = [pscustomobject]@{ Platform = $Platform; Endpoint = $Endpoint; HomeDirectory = $HomeDirectory }
    $evidencePath = Join-Path $script:TestRoot ('restore-evidence-invalid-validated-engine-' + $CaseName + '.json')
    $result = Invoke-LaExclusivaRestoreLab -BackupPath $bundle.BackupPath -DockerPath $script:FakeTools.docker -ValidatedDockerEngine $engine -EvidencePath $evidencePath
    Assert-Equal $result.Status 'NO_EJECUTADA' 'Un objeto ValidatedDockerEngine inseguro no ejecuta el laboratorio'
    Assert-True ($result.Status -cne 'APROBADA') 'Un endpoint inseguro nunca se informa como aprobado'
    Assert-Equal $script:State.DockerCalls.Count 0 'La validación del objeto precede a cualquier invocación Docker'
    $commands = @($script:State.DockerCalls | ForEach-Object {
        $commandIndex = if ($_.Arguments.Count -gt 2 -and $_.Arguments[0] -eq '--host') { 2 } else { 0 }
        if ($_.Arguments.Count -gt $commandIndex) { [string]$_.Arguments[$commandIndex] }
    })
    Assert-True ($commands -notcontains 'info') 'No invoca docker info para un objeto rechazado'
    Assert-True ($commands -notcontains 'run') 'No invoca docker run para un objeto rechazado'
    $imageInspectCalls = @($script:State.DockerCalls | Where-Object {
        $commandIndex = if ($_.Arguments.Count -gt 2 -and $_.Arguments[0] -eq '--host') { 2 } else { 0 }
        $_.Arguments.Count -gt ($commandIndex + 1) -and $_.Arguments[$commandIndex] -eq 'image' -and $_.Arguments[$commandIndex + 1] -eq 'inspect'
    })
    Assert-Equal $imageInspectCalls.Count 0 'No invoca docker image inspect para un objeto rechazado'
    Assert-True (Test-Path -LiteralPath $evidencePath -PathType Leaf) 'Conserva evidencia de la ejecución rechazada'
    $stored = Get-Content -LiteralPath $evidencePath -Raw | ConvertFrom-Json
    Assert-Equal $stored.status 'NO_EJECUTADA' 'La evidencia no declara una restauración exitosa'
    Assert-True ($stored.status -cne 'APROBADA') 'La evidencia rechazada nunca declara APROBADA'
    $approvedChecks = @($stored.checks | Where-Object { $_.status -eq 'aprobada' })
    Assert-Equal $approvedChecks.Count 0 'La evidencia rechazada no contiene comprobaciones de restauración aprobadas'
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
        $dockerArguments = @($ArgumentList)
        $script:State.DockerCalls.Add([pscustomobject]@{ Arguments = $dockerArguments })
        $commandIndex = if ($dockerArguments.Count -gt 2 -and $dockerArguments[0] -eq '--host') { 2 } else { 0 }
        $commandName = if ($dockerArguments.Count -gt $commandIndex) { [string]$dockerArguments[$commandIndex] } else { '' }
        if ($dockerArguments[0] -eq '--host') {
            $script:State.DockerPinnedEnvironments.Add([pscustomobject]@{
                DockerHost = [Environment]::GetEnvironmentVariable('DOCKER_HOST',[EnvironmentVariableTarget]::Process)
                DockerContext = [Environment]::GetEnvironmentVariable('DOCKER_CONTEXT',[EnvironmentVariableTarget]::Process)
            })
        }
        if ($commandName -eq 'context' -and $dockerArguments.Count -gt ($commandIndex + 1)) {
            $contextCommand = [string]$dockerArguments[$commandIndex + 1]
            if ($contextCommand -eq 'show') { return New-FakeNativeResult -ExitCode $script:State.DockerContextShowExitCode -Output $script:State.DockerContextName }
            if ($contextCommand -eq 'inspect') { return New-FakeNativeResult -ExitCode $script:State.DockerContextInspectExitCode -Output $script:State.DockerEndpoint }
        }
        if ($commandName -eq 'info') { return New-FakeNativeResult -ExitCode $script:State.DockerInfoExitCode -Output '27.0.1' }
        if ($commandName -eq 'image' -and $dockerArguments[$commandIndex + 1] -eq 'inspect') { return New-FakeNativeResult -ExitCode $script:State.DockerImageInspectExitCode -Output 'sha256:fixture' }
        if ($commandName -eq 'run') { return New-FakeNativeResult -Output 'fixture-container-id' }
        if ($commandName -eq 'stop') { $script:State.StopCalls++; return New-FakeNativeResult -Output 'stopped' }
        if ($commandName -eq 'cp') { return New-FakeNativeResult }
        if ($commandName -eq 'exec') {
            $command = [string]$dockerArguments[$commandIndex + 2]
            if ($command -eq 'pg_isready') { return New-FakeNativeResult -Output 'accepting connections' }
            if ($command -eq 'createdb') { $script:State.CreatedDatabases++; return New-FakeNativeResult }
            if ($command -eq 'pg_restore' -and $dockerArguments -contains '--list') { return New-FakeNativeResult -Output 'Archive created at fixture; TOC Entries: 3' }
            if ($command -eq 'pg_restore') {
                $script:State.RestoreCalls++
                if ($script:State.FailRestore) { return New-FakeNativeResult -ExitCode 1 }
                return New-FakeNativeResult
            }
            if ($command -eq 'psql') {
                $sqlIndex = [Array]::IndexOf($dockerArguments,'-c')
                $sql = if ($sqlIndex -ge 0) { [string]$dockerArguments[$sqlIndex + 1] } else { '' }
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
        Assert-Equal $check.Manifest.schemaVersions[-1] 'V118' 'El manifiesto registra V118'
        Assert-Equal $check.Manifest.files.Count 3 'Incluye volcado, foto y PDF'
        $script:ValidManifest = $check.Manifest
        $json = Get-Content -LiteralPath (Join-Path $bundle.BackupPath 'manifest.json') -Raw
        Assert-True (-not $json.Contains('password')) 'El manifiesto no incluye contraseña'
        Assert-BackupPathOutsideRepository -Path $bundle.BackupPath -RepositoryRoot $script:RepoRoot
    }
    Invoke-Case 'carpetas de fotos y reportes vacías generan paquete válido' {
        Reset-FakeState
        $emptyImages = Join-Path $script:TestRoot 'empty-images'
        $emptyReports = Join-Path $script:TestRoot 'empty-reports'
        $emptyDestination = Join-Path $script:TestRoot 'empty-bundle'
        New-Item -ItemType Directory -Path $emptyImages,$emptyReports -ErrorAction Stop | Out-Null
        $previousImages = $script:State.Images
        $script:State.Images = @()
        try {
            $emptyBundle = New-LaExclusivaBackupBundle -DatabaseName 'la_exclusiva_test' -DatabaseUser 'postgres' -HostName 'localhost' -Port 5432 -DestinationRoot $emptyDestination -ImagesDirectory $emptyImages -ReportsDirectory $emptyReports -ConfirmDatabaseName 'la_exclusiva_test' -MaintenanceWindowConfirmed -PsqlPath $script:FakeTools.psql -PgDumpPath $script:FakeTools.pg_dump -PgRestorePath $script:FakeTools.pg_restore
            Assert-Equal $emptyBundle.Status 'VALIDO' 'Las fuentes vacías deben completar el respaldo'
            Assert-Equal $emptyBundle.FileCount 1 'El paquete vacío de adjuntos conserva solo el volcado de la base'
            $check = Test-LaExclusivaBackupBundle -BackupPath $emptyBundle.BackupPath -PgRestorePath $script:FakeTools.pg_restore
            Assert-Equal $check.Status 'VALIDO' 'El verificador acepta el paquete sin imágenes ni reportes'
            Assert-Equal $check.Manifest.files.Count 1 'El manifiesto solo contiene el volcado PostgreSQL'
        } finally {
            $script:State.Images = $previousImages
        }
    }
    Invoke-Case 'paquete anterior a V118 queda incompleto para el esquema actual' {
        $copy = Copy-FakeBundle $bundle.BackupPath 'missing-v116'
        $manifestPath = Join-Path $copy 'manifest.json'
        $manifest = Get-Content -LiteralPath $manifestPath -Raw | ConvertFrom-Json
        $manifest.schemaVersions = @($manifest.schemaVersions | Where-Object { $_ -ne 'V118' })
        $manifest | ConvertTo-Json -Depth 30 | Set-Content -LiteralPath $manifestPath -Encoding utf8
        $result = Test-LaExclusivaBackupBundle -BackupPath $copy -PgRestorePath $script:FakeTools.pg_restore
        Assert-Equal $result.Status 'INCOMPLETO' 'El esquema V117 no se presenta como el esquema vigente V118'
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
    Invoke-Case 'acepta el socket Unix local aunque el contexto no se llame default' {
        Reset-FakeState
        $script:State.DockerContextName = 'linux-local'
        $script:State.DockerEndpoint = 'unix:///var/run/docker.sock'
        $engine = Resolve-BackupDockerEngine -DockerPath $script:FakeTools.docker -Platform Linux -Environment @{ HOME='/home/fixture'; DOCKER_HOST=''; DOCKER_CONTEXT='' }
        Assert-Equal $engine.ContextName 'linux-local' 'Se inspecciona el contexto activo por nombre'
        Assert-Equal $engine.Endpoint 'unix:///var/run/docker.sock' 'Se acepta el socket Unix local estándar'
        $hostEngine = Resolve-BackupDockerEngine -DockerPath $script:FakeTools.docker -Platform Linux -Environment @{ HOME='/home/fixture'; DOCKER_HOST='unix:///run/docker.sock'; DOCKER_CONTEXT='' }
        Assert-Equal $hostEngine.Endpoint 'unix:///run/docker.sock' 'Se valida DOCKER_HOST cuando no prevalece DOCKER_CONTEXT'
        Assert-Equal $hostEngine.EndpointSource 'DOCKER_HOST' 'Se identifica la fuente del endpoint efectivo'
    }
    Invoke-Case 'acepta Docker Desktop por named pipe local de Windows' {
        Reset-FakeState
        $script:State.DockerContextName = 'default'
        $script:State.DockerEndpoint = 'npipe:////./pipe/docker_engine'
        $engine = Resolve-BackupDockerEngine -DockerPath $script:FakeTools.docker -Platform Windows -Environment @{ HOME='C:\fixture'; DOCKER_HOST=''; DOCKER_CONTEXT='' }
        Assert-Equal $engine.Endpoint 'npipe:////./pipe/docker_engine' 'Se acepta el named pipe local estándar de Docker Desktop para Windows'
        Assert-Equal $engine.ContextName 'default' 'La validación comprueba el endpoint y no confía solo en el nombre del contexto'
    }
    Invoke-Case 'acepta desktop-linux con dockerDesktopLinuxEngine' {
        Reset-FakeState
        $script:State.DockerContextName = 'desktop-linux'
        $script:State.DockerEndpoint = 'npipe:////./pipe/dockerDesktopLinuxEngine'
        $engine = Resolve-BackupDockerEngine -DockerPath $script:FakeTools.docker -Platform Windows -Environment @{ HOME='C:\fixture'; DOCKER_HOST=''; DOCKER_CONTEXT='desktop-linux' }
        Assert-Equal $engine.ContextName 'desktop-linux' 'Se inspecciona el contexto activo de Docker Desktop'
        Assert-Equal $engine.Endpoint 'npipe:////./pipe/dockerDesktopLinuxEngine' 'Se acepta el named pipe local para el motor Linux de Docker Desktop'
        Assert-Equal $engine.EndpointSource 'context' 'El endpoint efectivo proviene del contexto seleccionado'
    }
    Invoke-Case 'rechaza contexto remoto aunque se llame default' {
        Reset-FakeState
        $script:State.DockerContextName = 'default'
        $script:State.DockerEndpoint = 'ssh://operator@example.invalid'
        Assert-Throws { Resolve-BackupDockerEngine -DockerPath $script:FakeTools.docker -Platform Linux -Environment @{ HOME='/home/fixture'; DOCKER_HOST=''; DOCKER_CONTEXT='' } } 'Un contexto default remoto también debe rechazarse'
        Assert-Equal (Get-TestDockerRunCalls).Count 0 'Inspeccionar un contexto nunca arranca contenedores'
    }
    Invoke-Case 'rechaza DOCKER_HOST TCP aunque el contexto sea local' {
        Reset-FakeState
        $script:State.DockerEndpoint = 'unix:///var/run/docker.sock'
        Assert-Throws { Resolve-BackupDockerEngine -DockerPath $script:FakeTools.docker -Platform Linux -Environment @{ HOME='/home/fixture'; DOCKER_HOST='tcp://127.0.0.1:2375'; DOCKER_CONTEXT='' } } 'DOCKER_HOST por TCP no se acepta ni en loopback'
    }
    Invoke-Case 'DOCKER_CONTEXT remoto prevalece sobre DOCKER_HOST y se rechaza' {
        Reset-FakeState
        $script:State.DockerContextName = 'remote-production'
        $script:State.DockerEndpoint = 'ssh://operator@example.invalid'
        Assert-Throws { Resolve-BackupDockerEngine -DockerPath $script:FakeTools.docker -Platform Linux -Environment @{ HOME='/home/fixture'; DOCKER_HOST='unix:///var/run/docker.sock'; DOCKER_CONTEXT='remote-production' } } 'No debe elegirse el DOCKER_HOST local cuando DOCKER_CONTEXT apunta a un motor remoto'
    }
    Invoke-Case 'rechaza endpoint Unix desconocido o no verificable' {
        Reset-FakeState
        $script:State.DockerEndpoint = 'unix:///tmp/arbitrary-docker.sock'
        Assert-Throws { Resolve-BackupDockerEngine -DockerPath $script:FakeTools.docker -Platform Linux -Environment @{ HOME='/home/fixture'; DOCKER_HOST=''; DOCKER_CONTEXT='' } } 'Un socket ajeno a las ubicaciones locales admitidas debe rechazarse'
    }
    Invoke-Case 'rechaza named pipes de Windows arbitrarios' {
        Reset-FakeState
        $script:State.DockerEndpoint = 'npipe:////./pipe/dockerEngineOther'
        Assert-Throws { Resolve-BackupDockerEngine -DockerPath $script:FakeTools.docker -Platform Windows -Environment @{ HOME='C:\fixture'; DOCKER_HOST=''; DOCKER_CONTEXT='' } } 'Solo se aceptan los dos named pipes locales reconocidos'
    }
    Invoke-Case 'cambio de contexto entre validación y ejecución no redirige el motor fijado' {
        Reset-FakeState
        $script:State.DockerContextName = 'linux-local'
        $script:State.DockerEndpoint = 'unix:///var/run/docker.sock'
        $engine = Resolve-BackupDockerEngine -DockerPath $script:FakeTools.docker -Platform Linux -Environment @{ HOME='/home/fixture'; DOCKER_HOST=''; DOCKER_CONTEXT='' }
        Set-TestDockerEnvironment -DockerHost '' -DockerContext 'remote-after-validation'
        try {
            $result = Invoke-BackupDockerNativeCommand -DockerPath $script:FakeTools.docker -DockerEngine $engine -ArgumentList @('run','--rm','fixture-image')
            Assert-Equal $result.ExitCode 0 'Se invoca el comando simulado con el motor fijado'
            $runCall = @(Get-TestDockerRunCalls)
            Assert-Equal $runCall.Count 1 'El comando run se ejecuta una sola vez'
            Assert-Equal $runCall[0].Arguments[1] 'unix:///var/run/docker.sock' 'La ejecución usa el endpoint validado aunque cambie DOCKER_CONTEXT'
            Assert-True ($script:State.DockerPinnedEnvironments.Count -eq 1 -and [string]::IsNullOrEmpty($script:State.DockerPinnedEnvironments[0].DockerHost) -and [string]::IsNullOrEmpty($script:State.DockerPinnedEnvironments[0].DockerContext)) 'DOCKER_HOST y DOCKER_CONTEXT se limpian durante el comando fijado'
            Assert-Equal ([Environment]::GetEnvironmentVariable('DOCKER_CONTEXT',[EnvironmentVariableTarget]::Process)) 'remote-after-validation' 'Se restaura el entorno del llamador después del comando'
        } finally { Set-TestDockerEnvironment -DockerHost '' -DockerContext '' }
    }
    Invoke-Case 'fallos de inspección Docker detienen el laboratorio antes de docker run' {
        Reset-FakeState
        $script:State.DockerContextShowExitCode = 1
        Assert-Throws { Resolve-BackupDockerEngine -DockerPath $script:FakeTools.docker -Platform Linux -Environment @{ HOME='/home/fixture'; DOCKER_HOST=''; DOCKER_CONTEXT='' } } 'El fallo de context show debe detener la verificación'
        Assert-Equal (Get-TestDockerRunCalls).Count 0 'No ejecuta docker run tras fallar context show'
        Reset-FakeState
        $script:State.DockerContextInspectExitCode = 1
        Assert-Throws { Resolve-BackupDockerEngine -DockerPath $script:FakeTools.docker -Platform Linux -Environment @{ HOME='/home/fixture'; DOCKER_HOST=''; DOCKER_CONTEXT='' } } 'El fallo de context inspect debe propagarse como rechazo'
        Assert-Equal (Get-TestDockerRunCalls).Count 0 'No ejecuta docker run tras fallar context inspect'
        Reset-FakeState
        $script:State.DockerContextInspectExitCode = 1
        $contextEvidence = Join-Path $script:TestRoot 'restore-evidence-context-inspect-failure.json'
        $contextResult = Invoke-LaExclusivaRestoreLab -BackupPath $bundle.BackupPath -DockerPath $script:FakeTools.docker -EvidencePath $contextEvidence
        Assert-Equal $contextResult.Status 'NO_EJECUTADA' 'No verifica motor si falla context inspect'
        Assert-Equal (Get-TestDockerRunCalls).Count 0 'No ejecuta docker run cuando no verifica el endpoint'
        Reset-FakeState
        $script:State.DockerInfoExitCode = 1
        $evidence = Join-Path $script:TestRoot 'restore-evidence-docker-info-failure.json'
        $result = Invoke-LaExclusivaRestoreLab -BackupPath $bundle.BackupPath -DockerPath $script:FakeTools.docker -EvidencePath $evidence
        Assert-Equal $result.Status 'NO_EJECUTADA' 'No verifica motor disponible si docker info falla'
        Assert-Equal (Get-TestDockerRunCalls).Count 0 'No ejecuta docker run cuando falla la inspección real del motor'
    }
    Invoke-Case 'ningún endpoint rechazado llega a docker run' {
        $scenarios = @(
            @{ Name='contexto SSH'; ContextName='default'; Endpoint='ssh://operator@example.invalid'; DockerHost=''; DockerContext='' },
            @{ Name='DOCKER_HOST TCP'; ContextName='default'; Endpoint=$script:LocalDockerEndpoint; DockerHost='tcp://127.0.0.1:2375'; DockerContext='' },
            @{ Name='DOCKER_CONTEXT remoto'; ContextName='remote-production'; Endpoint='ssh://operator@example.invalid'; DockerHost=''; DockerContext='remote-production' },
            @{ Name='socket Unix desconocido'; ContextName='default'; Endpoint='unix:///tmp/arbitrary-docker.sock'; DockerHost=''; DockerContext='' }
        )
        $index = 0
        foreach ($scenario in $scenarios) {
            Reset-FakeState
            $script:State.DockerContextName = $scenario.ContextName
            $script:State.DockerEndpoint = $scenario.Endpoint
            Set-TestDockerEnvironment -DockerHost $scenario.DockerHost -DockerContext $scenario.DockerContext
            try {
                $evidence = Join-Path $script:TestRoot ('restore-evidence-rejected-' + $index + '.json')
                $result = Invoke-LaExclusivaRestoreLab -BackupPath $bundle.BackupPath -DockerPath $script:FakeTools.docker -EvidencePath $evidence
                Assert-Equal $result.Status 'NO_EJECUTADA' ('Endpoint rechazado como no ejecutable: ' + $scenario.Name)
                Assert-Equal (Get-TestDockerRunCalls).Count 0 ('No debe llamar docker run para ' + $scenario.Name)
            } finally { Set-TestDockerEnvironment -DockerHost '' -DockerContext '' }
            $index++
        }
    }
    Invoke-Case 'ValidatedDockerEngine TCP remoto se rechaza antes de Docker y deja evidencia NO_EJECUTADA' {
        Assert-ValidatedDockerEngineRejected -CaseName 'tcp' -Platform Linux -Endpoint 'tcp://127.0.0.1:2375' -HomeDirectory '/home/fixture'
    }
    Invoke-Case 'ValidatedDockerEngine SSH remoto se rechaza antes de Docker y deja evidencia NO_EJECUTADA' {
        Assert-ValidatedDockerEngineRejected -CaseName 'ssh' -Platform Linux -Endpoint 'ssh://operator@example.invalid' -HomeDirectory '/home/fixture'
    }
    Invoke-Case 'ValidatedDockerEngine named pipe arbitrario se rechaza antes de Docker y deja evidencia NO_EJECUTADA' {
        Assert-ValidatedDockerEngineRejected -CaseName 'named-pipe' -Platform Windows -Endpoint 'npipe:////./pipe/arbitrary_engine' -HomeDirectory 'C:\fixture'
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
        $runCall = @(Get-TestDockerRunCalls)[0]
        Assert-Equal $runCall.Arguments[1] $script:LocalDockerEndpoint 'La creación usa el endpoint local previamente validado'
        Assert-True ($runCall.Arguments -contains '--network' -and $runCall.Arguments -contains 'none') 'La red del clúster es none'
        Assert-True ($runCall.Arguments -notcontains '-p' -and $runCall.Arguments -notcontains '--publish') 'No publica puertos'
        $backupMounts = @($runCall.Arguments | Where-Object { $_ -is [string] -and $_.EndsWith(':/backup-input:ro', [System.StringComparison]::Ordinal) })
        Assert-Equal $backupMounts.Count 1 'El paquete verificado se monta una sola vez y en solo lectura'
        Assert-True ($backupMounts[0].StartsWith([System.IO.Path]::GetFullPath($bundle.BackupPath), [System.StringComparison]::OrdinalIgnoreCase)) 'El laboratorio solo monta el paquete seleccionado'
        $archiveCopyCall = @($script:State.DockerCalls | Where-Object { $_.Arguments[0] -eq '--host' -and $_.Arguments[2] -eq 'exec' -and $_.Arguments[4] -eq 'cp' })[0].Arguments
        Assert-True ($archiveCopyCall -contains '--' -and $archiveCopyCall -contains '/backup-input/database.dump' -and $archiveCopyCall -contains '/tmp/backup.dump') 'Solo el archivo PostgreSQL se copia al tmpfs temporal'
        $databaseClientCalls = @($script:State.DockerCalls | Where-Object {
            $_.Arguments[0] -eq '--host' -and $_.Arguments[2] -eq 'exec' -and ($_.Arguments[4] -in @('psql','createdb') -or ($_.Arguments[4] -eq 'pg_restore' -and $_.Arguments -contains '--single-transaction'))
        })
        Assert-True ($databaseClientCalls.Count -ge 5) 'Se consultan la base y tablas restauradas mediante el endpoint del laboratorio'
        foreach ($databaseClientCall in $databaseClientCalls) {
            $hostIndex = [Array]::IndexOf($databaseClientCall.Arguments, '-h')
            $portIndex = [Array]::IndexOf($databaseClientCall.Arguments, '-p')
            Assert-True ($hostIndex -ge 0 -and $hostIndex + 1 -lt $databaseClientCall.Arguments.Count -and $databaseClientCall.Arguments[$hostIndex + 1] -eq '127.0.0.1') 'El cliente PostgreSQL usa el host loopback del contenedor'
            Assert-True ($portIndex -ge 0 -and $portIndex + 1 -lt $databaseClientCall.Arguments.Count -and $databaseClientCall.Arguments[$portIndex + 1] -eq '55432') 'El cliente PostgreSQL usa el puerto aislado del contenedor'
        }
        $pinnedCalls = @($script:State.DockerCalls | Where-Object { $_.Arguments.Count -gt 2 -and $_.Arguments[0] -eq '--host' })
        Assert-True ($pinnedCalls.Count -gt 5) 'Todas las operaciones del motor usan la fijación explícita por endpoint'
        foreach ($pinnedCall in $pinnedCalls) { Assert-Equal $pinnedCall.Arguments[1] $script:LocalDockerEndpoint 'No se cambia de motor entre comprobación, restauración y limpieza' }
        $restoreCall = @($script:State.DockerCalls | Where-Object { $_.Arguments -contains '--single-transaction' })[0].Arguments
        foreach ($safe in @('--no-owner','--no-privileges','--exit-on-error','--single-transaction')) { Assert-True ($restoreCall -contains $safe) ('Falta opción segura ' + $safe) }
        foreach ($unsafe in @('--clean','--create','dropdb')) { Assert-True ($restoreCall -notcontains $unsafe) ('No debe usar opción destructiva ' + $unsafe) }
    }
    Invoke-Case 'ValidatedDockerEngine local previamente validado conserva endpoint en restauración y limpieza' {
        Reset-FakeState
        $script:State.ExistingLabDatabase = '0'
        $platform = if ([Environment]::OSVersion.Platform -eq [PlatformID]::Win32NT) { 'Windows' } else { 'Linux' }
        $homeDirectory = if ($platform -eq 'Windows') { 'C:\fixture' } else { '/home/fixture' }
        $engine = Resolve-BackupDockerEngine -DockerPath $script:FakeTools.docker -Platform $platform -Environment @{ HOME=$homeDirectory; DOCKER_HOST=''; DOCKER_CONTEXT='' }
        Assert-Equal $engine.Endpoint $script:LocalDockerEndpoint 'El objeto positivo procede del resolvedor de endpoints locales'
        $script:State.DockerCalls.Clear()
        $script:State.DockerPinnedEnvironments.Clear()
        $evidencePath = Join-Path $script:TestRoot 'restore-evidence-validated-local-engine.json'
        $result = Invoke-LaExclusivaRestoreLab -BackupPath $bundle.BackupPath -DockerPath $script:FakeTools.docker -ValidatedDockerEngine $engine -EvidencePath $evidencePath
        Assert-Equal $result.Status 'APROBADA' ('Un motor local previamente validado debe completar: ' + ($result.Issues -join '; '))
        Assert-True $result.CleanupSucceeded 'La limpieza del ensayo local se completa'
        Assert-Equal $script:State.StopCalls 1 'El contenedor se detiene durante la limpieza'
        $stored = Get-Content -LiteralPath $evidencePath -Raw | ConvertFrom-Json
        Assert-Equal $stored.status 'APROBADA' 'La evidencia positiva corresponde a la restauración simulada completa'
        $calls = @($script:State.DockerCalls.ToArray())
        $pinnedCalls = Get-TestDockerPinnedCalls
        Assert-True ($calls.Count -gt 5) 'La ruta con ValidatedDockerEngine ejecuta comprobación, restauración y limpieza'
        Assert-Equal $pinnedCalls.Count $calls.Count 'Todas las llamadas Docker de la restauración recibida usan endpoint explícito'
        foreach ($call in $calls) { Assert-Equal $call.Arguments[1] $engine.Endpoint 'El endpoint previamente validado se conserva incluso al limpiar' }
        $subcommands = @($pinnedCalls | ForEach-Object { [string]$_.Arguments[2] })
        foreach ($expected in @('info','image','run','exec','stop')) { Assert-True ($subcommands -contains $expected) ('El endpoint validado alcanza ' + $expected) }
        $imageInspectCalls = @($pinnedCalls | Where-Object { $_.Arguments[2] -eq 'image' -and $_.Arguments[3] -eq 'inspect' })
        Assert-True ($imageInspectCalls.Count -gt 0) 'La inspección de imagen usa el motor previamente validado'
        foreach ($environment in $script:State.DockerPinnedEnvironments) {
            Assert-True ([string]::IsNullOrEmpty($environment.DockerHost) -and [string]::IsNullOrEmpty($environment.DockerContext)) 'Las llamadas fijadas no heredan selectores Docker del entorno'
        }
    }
    Invoke-Case 'desktop-linux conserva dockerDesktopLinuxEngine en info, run, exec y stop' {
        Reset-FakeState
        $script:State.ExistingLabDatabase = '0'
        $script:State.DockerContextName = 'desktop-linux'
        $script:State.DockerEndpoint = 'npipe:////./pipe/dockerDesktopLinuxEngine'
        $engine = Resolve-BackupDockerEngine -DockerPath $script:FakeTools.docker -Platform Windows -Environment @{ HOME='C:\fixture'; DOCKER_HOST=''; DOCKER_CONTEXT='desktop-linux' }
        $evidence = Join-Path $script:TestRoot 'restore-evidence-desktop-linux.json'
        $result = Invoke-LaExclusivaRestoreLab -BackupPath $bundle.BackupPath -DockerPath $script:FakeTools.docker -ValidatedDockerEngine $engine -EvidencePath $evidence
        Assert-Equal $result.Status 'APROBADA' ('El ensayo simulado con desktop-linux debe completar: ' + ($result.Issues -join '; '))
        Assert-True $result.CleanupSucceeded 'Se confirma limpieza con el motor fijado de desktop-linux'
        Assert-Equal $script:State.StopCalls 1 'El contenedor de desktop-linux se detiene'
        $pinnedCalls = Get-TestDockerPinnedCalls
        Assert-True ($pinnedCalls.Count -gt 5) 'Las operaciones del ensayo usan el endpoint fijado'
        foreach ($call in $pinnedCalls) { Assert-Equal $call.Arguments[1] 'npipe:////./pipe/dockerDesktopLinuxEngine' 'No se sustituye el endpoint de desktop-linux' }
        $subcommands = @($pinnedCalls | ForEach-Object { [string]$_.Arguments[2] })
        foreach ($expected in @('info','image','run','exec','stop')) { Assert-True ($subcommands -contains $expected) ('Falta la operación Docker fijada: ' + $expected) }
        foreach ($environment in $script:State.DockerPinnedEnvironments) {
            Assert-True ([string]::IsNullOrEmpty($environment.DockerHost) -and [string]::IsNullOrEmpty($environment.DockerContext)) 'No se heredan selectores de motor durante las operaciones fijadas'
        }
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
        $schema = $result.Checks | Where-Object { $_.requisito -eq 'Esquema requerido V118' }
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
    [Environment]::SetEnvironmentVariable('DOCKER_HOST',$script:OriginalDockerHost,[EnvironmentVariableTarget]::Process)
    [Environment]::SetEnvironmentVariable('DOCKER_CONTEXT',$script:OriginalDockerContext,[EnvironmentVariableTarget]::Process)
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
