[CmdletBinding(SupportsShouldProcess = $true, ConfirmImpact = 'None')]
param(
    [Parameter(Mandatory)][string]$BackupPath,
    [string]$DockerPath,
    [string]$PostgresImage = 'postgres:18-bookworm@sha256:194e55feb2597b1465dbee81cc9fd8d204566cd2eb42c8d22fd6c931a38781b1',
    [string]$EvidencePath,
    [string]$LabDatabaseName,
    [ValidateRange(1,64)][int]$LabStorageGiB = 4
)

$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'OperationalBackup.psm1') -Force -ErrorAction Stop
if (-not $PSCmdlet.ShouldProcess('clúster PostgreSQL temporal con red aislada', 'Ensayar la restauración')) {
    Write-Output 'SIMULACIÓN: no se inició Docker ni se restauró ninguna base.'
    exit 0
}
$result = Invoke-LaExclusivaRestoreLab -BackupPath $BackupPath -DockerPath $DockerPath -PostgresImage $PostgresImage -EvidencePath $EvidencePath -LabDatabaseName $LabDatabaseName -LabStorageGiB $LabStorageGiB
Write-Output ('Estado de restauración: {0}' -f $result.Status)
Write-Output $result.Summary
if ($result.EvidencePath) { Write-Output ('Evidencia: {0}' -f $result.EvidencePath) }
foreach ($issue in $result.Issues) { Write-Output ('- {0}' -f $issue) }
switch ($result.Status) {
    'APROBADA' { exit 0 }
    'NO_EJECUTADA' { exit 5 }
    default { exit 1 }
}
