[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$BackupPath,
    [string]$PgRestorePath
)

$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'OperationalBackup.psm1') -Force -ErrorAction Stop
try { $result = Test-LaExclusivaBackupBundle -BackupPath $BackupPath -PgRestorePath $PgRestorePath }
catch { $result = [pscustomobject]@{ Status = 'ERROR_CONFIGURACION'; Summary = 'No se pudo completar la verificación por configuración o acceso.'; Issues = @('Ruta o permisos insuficientes.') } }
Write-Output ('Estado: {0}' -f $result.Status)
Write-Output $result.Summary
foreach ($issue in $result.Issues) { Write-Output ('- {0}' -f $issue) }
switch ($result.Status) {
    'VALIDO' { exit 0 }
    'INCOMPLETO' { exit 2 }
    'CORRUPTO' { exit 3 }
    'ERROR_CONFIGURACION' { exit 4 }
    default { exit 5 }
}
