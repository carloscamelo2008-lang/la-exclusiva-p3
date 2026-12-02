[CmdletBinding(SupportsShouldProcess = $true, ConfirmImpact = 'None')]
param(
    [Parameter(Mandatory)][ValidatePattern('^[A-Za-z0-9_][A-Za-z0-9_.-]{0,62}$')][string]$DatabaseName,
    [Parameter(Mandatory)][string]$ConfirmDatabaseName,
    [string]$DatabaseUser = $env:LAEXCLUSIVA_DB_USER,
    [ValidateSet('localhost','127.0.0.1')][string]$HostName = 'localhost',
    [ValidateRange(1,65535)][int]$Port = 5432,
    [string]$DestinationRoot = (Join-Path $HOME 'La Exclusiva\Respaldos'),
    [string]$ImagesDirectory = $(if ($env:LAEXCLUSIVA_PRODUCT_IMAGES_DIR) { $env:LAEXCLUSIVA_PRODUCT_IMAGES_DIR } else { Join-Path $HOME 'La Exclusiva\Productos' }),
    [string]$ReportsDirectory = $(if ($env:LAEXCLUSIVA_REPORTS_DIR) { $env:LAEXCLUSIVA_REPORTS_DIR } else { Join-Path $HOME 'La Exclusiva\Reportes' }),
    [Parameter(Mandatory)][switch]$MaintenanceWindowConfirmed,
    [string]$PsqlPath,
    [string]$PgDumpPath,
    [string]$PgRestorePath
)

$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'OperationalBackup.psm1') -Force -ErrorAction Stop

if (-not $PSCmdlet.ShouldProcess('respaldo PostgreSQL y archivos locales', 'Crear paquete fuera del repositorio')) {
    Write-Output 'SIMULACIÓN: no se conectó a PostgreSQL ni se crearon archivos.'
    exit 0
}

try {
    $result = New-LaExclusivaBackupBundle -DatabaseName $DatabaseName -DatabaseUser $DatabaseUser -HostName $HostName -Port $Port `
        -DestinationRoot $DestinationRoot -ImagesDirectory $ImagesDirectory -ReportsDirectory $ReportsDirectory `
        -ConfirmDatabaseName $ConfirmDatabaseName -MaintenanceWindowConfirmed:$MaintenanceWindowConfirmed `
        -PsqlPath $PsqlPath -PgDumpPath $PgDumpPath -PgRestorePath $PgRestorePath
    Write-Output 'Respaldo válido creado.'
    Write-Output ('Archivos incluidos: {0}' -f $result.FileCount)
    Write-Output ('Ubicación protegida: {0}' -f $result.BackupPath)
    exit 0
} catch {
    Write-Error $_.Exception.Message
    exit 1
}
