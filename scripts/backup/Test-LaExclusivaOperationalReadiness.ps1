[CmdletBinding()]
param(
    [string]$BackupPath,
    [switch]$InspectDatabase,
    [string]$ConfirmDatabaseName,
    [string]$PsqlPath,
    [string]$PgRestorePath,
    [string]$ImagesDirectory,
    [string]$ReportsDirectory
)

$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'OperationalBackup.psm1') -Force -ErrorAction Stop
$result = Get-LaExclusivaOperationalReadiness -BackupPath $BackupPath -InspectDatabase:$InspectDatabase `
    -ConfirmDatabaseName $ConfirmDatabaseName -PsqlPath $PsqlPath -PgRestorePath $PgRestorePath `
    -ImagesDirectory $ImagesDirectory -ReportsDirectory $ReportsDirectory
Write-Output ('Preparación operativa: {0}' -f $result.Status)
$result.Checks | Format-Table -Property requisito,estado,detalle -Wrap -AutoSize
if ($result.Status -eq 'LISTO') { exit 0 }
if ($result.Status -eq 'PENDIENTE') { exit 2 }
exit 1
