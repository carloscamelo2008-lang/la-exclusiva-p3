[CmdletBinding()]
param()
$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot '..\OperationalBackup.psm1') -Force -ErrorAction Stop

$postgresImage = 'postgres:18-bookworm@sha256:194e55feb2597b1465dbee81cc9fd8d204566cd2eb42c8d22fd6c931a38781b1'
$dockerCommand = Get-Command docker -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
if ($null -eq $dockerCommand) {
    Write-Output 'NO_EJECUTADA: Docker no está instalado; no se usó una instancia PostgreSQL existente.'
    exit 3
}
$dockerPath = $dockerCommand.Source
$dockerEngine = $null
try {
    $dockerEngine = Resolve-BackupDockerEngine -DockerPath $dockerPath
    $dockerInfo = Invoke-BackupDockerCheckedCommand -DockerPath $dockerPath -DockerEngine $dockerEngine -ArgumentList @('info','--format','{{.ServerVersion}}') -Operation 'Inspección del motor Docker local'
} catch {
    Write-Output 'NO_EJECUTADA: el contexto o endpoint Docker local no se pudo verificar; no se usó una instancia PostgreSQL existente.'
    exit 3
}
$imageInfo = Invoke-BackupDockerNativeCommand -DockerPath $dockerPath -DockerEngine $dockerEngine -ArgumentList @('image','inspect',$postgresImage,'--format','{{.Id}}')
if ($imageInfo.ExitCode -ne 0 -or [string]::IsNullOrWhiteSpace([string]$imageInfo.Output)) {
    Write-Output 'NO_EJECUTADA: la imagen PostgreSQL fijada por digest no está disponible localmente; no se descargó automáticamente.'
    exit 3
}

$repoRoot = Get-BackupRepositoryRoot
$tempBase = [System.IO.Path]::GetFullPath([System.IO.Path]::GetTempPath())
$runId = [Guid]::NewGuid().ToString('N')
$runRoot = Join-Path $tempBase ('laexclusiva-backup-integration-' + $runId)
Assert-BackupPathOutsideRepository -Path $runRoot -RepositoryRoot $repoRoot
if (Test-Path -LiteralPath $runRoot) { throw 'La carpeta temporal ya existe.' }
New-Item -ItemType Directory -Path $runRoot -ErrorAction Stop | Out-Null

$containerName = 'laexclusiva-backup-source-' + $runId.Substring(0, 16)
$containerStarted = $false
$runnerInstalled = $false
$resultStatus = 'FALLIDA'
$failedStage = 'preparación'
$evidencePath = Join-Path $runRoot 'integration-evidence.json'
$imageDirectory = Join-Path $runRoot 'product-images'
$reportDirectory = Join-Path $runRoot 'reports'
$backupDirectory = Join-Path $runRoot 'bundles'
$toolDirectory = Join-Path $runRoot 'tools'
$fakeTools = @{}

function Invoke-DockerChecked {
    param([Parameter(Mandatory)][string[]]$Arguments, [Parameter(Mandatory)][string]$Operation)
    return Invoke-BackupDockerCheckedCommand -DockerPath $script:IntegrationDockerPath -DockerEngine $script:IntegrationDockerEngine -ArgumentList $Arguments -Operation $Operation
}
function Assert-IntegrationTreeNoLinks {
    param([Parameter(Mandatory)][string]$Directory)
    $items = @(Get-Item -LiteralPath $Directory -Force)
    $items += @(Get-ChildItem -LiteralPath $Directory -Force -Recurse -ErrorAction Stop)
    foreach ($item in $items) {
        if (($item.Attributes -band [System.IO.FileAttributes]::ReparsePoint) -ne 0) {
            throw 'La carpeta temporal contiene un enlace o punto de reanálisis.'
        }
    }
}

try {
    $script:IntegrationDockerPath = $dockerPath
    $script:IntegrationDockerEngine = $dockerEngine
    New-Item -ItemType Directory -Path $imageDirectory,$reportDirectory,$backupDirectory,$toolDirectory -ErrorAction Stop | Out-Null
    $png = [Convert]::FromBase64String('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+/jWYAAAAASUVORK5CYII=')
    $memory = New-Object System.IO.MemoryStream(,$png)
    try { $imageHash = (Get-FileHash -InputStream $memory -Algorithm SHA256).Hash.ToLowerInvariant() } finally { $memory.Dispose() }
    $imageName = $imageHash + '.png'
    [System.IO.File]::WriteAllBytes((Join-Path $imageDirectory $imageName), $png)
    [System.IO.File]::WriteAllBytes((Join-Path $reportDirectory 'fixture.pdf'), [System.Text.Encoding]::ASCII.GetBytes('%PDF-1.4' + [Environment]::NewLine + 'Fictional recovery fixture.' + [Environment]::NewLine))
    foreach ($name in @('psql','pg_dump','pg_restore')) {
        $path = Join-Path $toolDirectory ($name + '.exe')
        [System.IO.File]::WriteAllBytes($path, [byte[]]@())
        $fakeTools[$name] = $path
    }

    $volume = $runRoot + ':/shared'
    $failedStage = 'inicio del clúster PostgreSQL fuente aislado'
    [void](Invoke-DockerChecked -Arguments @('run','--pull=never','--detach','--rm','--name',$containerName,'--network','none',
        '--tmpfs','/var/lib/postgresql:rw,nosuid,nodev,size=1g','--tmpfs','/tmp:rw,nosuid,nodev,size=256m',
        '--volume',$volume,'--env','POSTGRES_HOST_AUTH_METHOD=trust','--env','POSTGRES_DB=la_exclusiva_test',
        $postgresImage,'postgres','-c','listen_addresses=127.0.0.1','-c','port=55432','-c',('cluster_name=' + $containerName)) -Operation 'Inicio del clúster temporal')
    $containerStarted = $true
    $ready = $false
    for ($attempt = 0; $attempt -lt 60; $attempt++) {
        $probe = Invoke-BackupDockerNativeCommand -DockerPath $dockerPath -DockerEngine $dockerEngine -ArgumentList @('exec',$containerName,'pg_isready','-h','127.0.0.1','-p','55432','-U','postgres','-d','postgres')
        if ($probe.ExitCode -eq 0) { $ready = $true; break }
        Start-Sleep -Milliseconds 500
    }
    if (-not $ready) { throw 'PostgreSQL fuente no quedó listo en 30 segundos.' }

    $failedStage = 'instalación de migraciones V001–V118 en el laboratorio'
    $installPath = Join-Path $repoRoot 'database/deployment/install.psql'
    $installContent = Get-Content -LiteralPath $installPath -Raw -ErrorAction Stop
    $migrationNameList = New-Object 'System.Collections.Generic.List[string]'
    $includePrefix = '\ir ../migrations/'
    foreach ($line in ($installContent -split '\r?\n')) {
        $trimmedLine = $line.Trim()
        if ($trimmedLine.StartsWith('\ir ', [System.StringComparison]::Ordinal)) {
            if (-not $trimmedLine.StartsWith($includePrefix, [System.StringComparison]::Ordinal)) { throw 'El instalador contiene una inclusión de migración fuera de la ruta esperada.' }
            $migrationName = $trimmedLine.Substring($includePrefix.Length)
            if ($migrationName -notmatch '^[A-Za-z0-9_.-]+\.sql$') { throw 'El instalador contiene un nombre de migración no permitido.' }
            $migrationNameList.Add($migrationName)
        }
    }
    $migrationNames = $migrationNameList.ToArray()
    if ($migrationNames.Count -ne 22) { throw ('El instalador contiene {0} inclusiones; se esperaban las 22 migraciones comerciales hasta V118.' -f $migrationNames.Count) }
    if ($migrationNames[-1] -cne 'V118__supplier_obligations_and_payments.sql') { throw 'La última inclusión del instalador debe ser V118.' }
    $labInstallContent = $installContent
    $migrationStagingDirectory = Join-Path $runRoot 'migrations'
    New-Item -ItemType Directory -Path $migrationStagingDirectory -ErrorAction Stop | Out-Null
    foreach ($migrationName in $migrationNames) {
        $labInstallContent = $labInstallContent.Replace('\ir ../migrations/' + $migrationName, '\i /shared/migrations/' + $migrationName)
        $migrationPath = Join-Path (Join-Path $repoRoot 'database/migrations') $migrationName
        if (-not (Test-Path -LiteralPath $migrationPath -PathType Leaf)) { throw ('Falta la migración declarada por el instalador: ' + $migrationName) }
        [System.IO.File]::Copy($migrationPath, (Join-Path $migrationStagingDirectory $migrationName), $false)
    }
    if ($labInstallContent -match '(?m)^\\ir\s+') { throw 'No se pudieron redirigir todos los includes del instalador al laboratorio temporal.' }
    $labInstallPath = Join-Path $runRoot 'integration-install.psql'
    [System.IO.File]::WriteAllText($labInstallPath, $labInstallContent, (New-Object System.Text.UTF8Encoding($false)))
    [void](Invoke-DockerChecked -Arguments @('exec',$containerName,'psql','-X','-v','ON_ERROR_STOP=1','-h','127.0.0.1','-p','55432','-U','postgres','-d','la_exclusiva_test','-f','/shared/integration-install.psql') -Operation 'Instalación de migraciones')

    $fixtureSql = @'
\set ON_ERROR_STOP on
BEGIN;
INSERT INTO public.customer (id, name, phone, address, balance)
VALUES ('CLI-BACKUP-FIXTURE-001', 'Cliente ficticio de restauración', '573000000001', 'Dirección de prueba', 7000.00);
INSERT INTO public.seller (id, name, phone, address) VALUES ('BKP_FIXTURE_SELLER', 'Vendedor ficticio', '573000000002', 'Dirección de prueba');
INSERT INTO public.user_account (username, password_hash, role, seller_id, created_at)
VALUES ('backup_fixture_admin', '$fixture$sin_credenciales', 'ADMINISTRATOR', NULL, TIMESTAMP '2026-01-01 12:00:00');
INSERT INTO public.beer_product (id, name, volume_ml, units_per_basket, container_type, image_filename)
VALUES ('BKP_FIXTURE_PRODUCT', 'Producto ficticio', 330, 24, 'NON_RETURNABLE_CAN', '__IMAGE_NAME__');
INSERT INTO public.product_price (product_id, presentation_code, price) VALUES ('BKP_FIXTURE_PRODUCT', 'UNIT', 2500.00);
INSERT INTO public.inventory_item (product_id, total_units) VALUES ('BKP_FIXTURE_PRODUCT', 20);
INSERT INTO public.stock_movement (product_id, movement_type, units, reason, occurred_at)
VALUES ('BKP_FIXTURE_PRODUCT', 'ENTRY', 24, 'Fixture de integración', TIMESTAMP '2026-01-01 12:00:00'),
       ('BKP_FIXTURE_PRODUCT', 'EXIT', 4, 'Venta ficticia', TIMESTAMP '2026-01-02 12:00:00');
INSERT INTO public.sale (id, created_at, seller_id, customer_id, idempotency_key, request_fingerprint)
VALUES ('BKP_FIXTURE_SALE', TIMESTAMP '2026-01-02 12:00:00', 'BKP_FIXTURE_SELLER', 'CLI-BACKUP-FIXTURE-001',
        'backup-fixture-sale-key', repeat('0', 64));
INSERT INTO public.sale_line (sale_id, product_id, presentation_code, quantity, units_per_basket_snapshot, unit_price, historical_product_name)
VALUES ('BKP_FIXTURE_SALE', 'BKP_FIXTURE_PRODUCT', 'UNIT', 4, 24, 2500.00, 'Producto ficticio');
INSERT INTO public.sale_payment (sale_id, amount, occurred_at, idempotency_key)
VALUES ('BKP_FIXTURE_SALE', 3000.00, TIMESTAMP '2026-01-02 12:00:00', 'backup-fixture-sale-payment');
INSERT INTO public.cash_movement (direction, category, amount, occurred_at, description, idempotency_key,
    request_fingerprint, source_type, source_reference, payment_method)
VALUES ('INCOME', 'SALE_INITIAL_PAYMENT', 3000.00, TIMESTAMP '2026-01-02 12:00:00', 'Abono ficticio',
    'backup-fixture-cash', repeat('0', 64), 'SALE_INITIAL', 'BKP_FIXTURE_SALE', 'EFECTIVO');
WITH obligation AS (
    INSERT INTO public.customer_general_obligation (customer_id, concept, original_amount, pending_amount, status,
        created_at, created_by_user_id, idempotency_key)
    SELECT 'CLI-BACKUP-FIXTURE-001', 'Obligación ficticia', 5000.00, 3000.00, 'OPEN',
        TIMESTAMP '2026-01-03 12:00:00', id, 'backup-fixture-obligation'
    FROM public.user_account WHERE username = 'backup_fixture_admin'
    RETURNING id, customer_id
)
INSERT INTO public.customer_general_debt_movement (customer_id, movement_type, amount, occurred_at, category,
    description, idempotency_key, request_fingerprint, obligation_id)
SELECT customer_id, 'DEBT_INCREASE', 5000.00, TIMESTAMP '2026-01-03 12:00:00', 'FIXTURE',
    'Aumento ficticio', 'backup-fixture-debt', repeat('0', 64), id
FROM obligation;
COMMIT;
'@
    $fixtureSql = $fixtureSql.Replace('__IMAGE_NAME__', $imageName)
    $fixturePath = Join-Path $runRoot 'fixture.sql'
    [System.IO.File]::WriteAllText($fixturePath, $fixtureSql, (New-Object System.Text.UTF8Encoding($false)))
    [void](Invoke-DockerChecked -Arguments @('exec',$containerName,'psql','-X','-v','ON_ERROR_STOP=1','-h','127.0.0.1','-p','55432','-U','postgres','-d','la_exclusiva_test','-f','/shared/fixture.sql') -Operation 'Carga de datos ficticios')

    $failedStage = 'respaldo real con pg_dump -Fc dentro del contenedor fuente'
    $expectedFixture = '7000.00|Producto ficticio|330|24|NON_RETURNABLE_CAN|' + $imageName + '|2500.00|20|BKP_FIXTURE_SELLER|backup-fixture-sale-key|4|2500.00|Producto ficticio|3000.00|backup-fixture-sale-payment|3000.00|EFECTIVO|5000.00|3000.00|5000.00|true|true|true|2|24|4'
    $fixtureValidationSql = @'
SELECT c.balance::text || '|' || p.name || '|' || p.volume_ml::text || '|' || p.units_per_basket::text || '|' ||
       p.container_type || '|' || p.image_filename || '|' || price.price::text || '|' || i.total_units::text || '|' ||
       seller.id || '|' || s.idempotency_key || '|' || sl.quantity::text || '|' || sl.unit_price::text || '|' || sl.historical_product_name || '|' ||
       sp.amount::text || '|' || sp.idempotency_key || '|' || cm.amount::text || '|' || cm.payment_method || '|' ||
       o.original_amount::text || '|' || o.pending_amount::text || '|' || gdm.amount::text || '|' ||
       (gdm.obligation_id = o.id)::text || '|' || (s.seller_id = seller.id)::text || '|' ||
       (sl.product_id = p.id)::text || '|' || stock.movement_count || '|' || stock.entry_units || '|' || stock.exit_units
FROM public.customer c
JOIN public.sale s ON s.customer_id = c.id
JOIN public.sale_line sl ON sl.sale_id = s.id
JOIN public.beer_product p ON p.id = sl.product_id
JOIN public.product_price price ON price.product_id = p.id AND price.presentation_code = 'UNIT'
JOIN public.inventory_item i ON i.product_id = p.id
JOIN public.seller seller ON seller.id = s.seller_id
JOIN public.sale_payment sp ON sp.sale_id = s.id
JOIN public.cash_movement cm ON cm.source_reference = s.id AND cm.source_type = 'SALE_INITIAL'
JOIN public.customer_general_obligation o ON o.customer_id = c.id
JOIN public.customer_general_debt_movement gdm ON gdm.obligation_id = o.id
CROSS JOIN LATERAL (
    SELECT count(*)::text AS movement_count,
           COALESCE(sum(units) FILTER (WHERE movement_type = 'ENTRY'), 0)::text AS entry_units,
           COALESCE(sum(units) FILTER (WHERE movement_type = 'EXIT'), 0)::text AS exit_units
    FROM public.stock_movement WHERE product_id = p.id
) stock
WHERE c.id = 'CLI-BACKUP-FIXTURE-001' AND s.id = 'BKP_FIXTURE_SALE';
'@
    $integrationState = [pscustomobject]@{
        DockerPath = $dockerPath
        DockerEngine = $dockerEngine
        RunRoot = $runRoot
        SourceContainer = $containerName
        FixtureValidationSql = $fixtureValidationSql
        ExpectedFixture = $expectedFixture
        FixtureConfirmed = $false
    }
    $runner = {
        param([string]$FilePath, [string[]]$ArgumentList)
        $tool = [System.IO.Path]::GetFileNameWithoutExtension($FilePath).ToLowerInvariant()
        if ($tool -eq 'docker') {
            $nativeOutput = @(& $integrationState.DockerPath @ArgumentList 2>&1)
            $nativeCode = [int]$LASTEXITCODE
            $nativeText = [string]::Join([Environment]::NewLine, @($nativeOutput | ForEach-Object { $_.ToString() }))
            $dockerCommandIndex = if ($ArgumentList.Count -gt 2 -and $ArgumentList[0] -eq '--host') { 2 } else { 0 }
            if ($nativeCode -eq 0 -and $ArgumentList.Count -gt ($dockerCommandIndex + 2) -and $ArgumentList[$dockerCommandIndex] -eq 'exec' -and
                $ArgumentList[$dockerCommandIndex + 2] -eq 'psql' -and $ArgumentList -contains 'SELECT image_filename FROM public.beer_product WHERE image_filename IS NOT NULL ORDER BY image_filename;') {
                $databaseIndex = [Array]::IndexOf($ArgumentList, '-d')
                if ($databaseIndex -lt 0 -or $databaseIndex + 1 -ge $ArgumentList.Count) { return [pscustomobject]@{ ExitCode = 86; Output = 'Fixture de restauración sin base de destino identificable.' } }
                $restoreContainer = [string]$ArgumentList[$dockerCommandIndex + 1]
                $restoreDatabase = [string]$ArgumentList[$databaseIndex + 1]
                $fixtureOutput = @(& $integrationState.DockerPath --host $integrationState.DockerEngine.Endpoint exec $restoreContainer psql -X -q -A -t -F '|' -v ON_ERROR_STOP=1 -h 127.0.0.1 -p 55432 -U postgres -d $restoreDatabase -c $integrationState.FixtureValidationSql 2>&1)
                $fixtureCode = [int]$LASTEXITCODE
                $fixtureText = [string]::Join([Environment]::NewLine, @($fixtureOutput | ForEach-Object { $_.ToString() })).Trim()
                if ($fixtureCode -ne 0 -or $fixtureText -cne $integrationState.ExpectedFixture) {
                    return [pscustomobject]@{ ExitCode = 86; Output = 'Los valores comerciales ficticios o sus relaciones no coinciden tras restaurar.' }
                }
                $integrationState.FixtureConfirmed = $true
            }
            return [pscustomobject]@{ ExitCode = $nativeCode; Output = $nativeText }
        }
        if ($tool -notin @('psql','pg_dump','pg_restore')) { return [pscustomobject]@{ ExitCode = 127; Output = '' } }
        $mapped = New-Object 'System.Collections.Generic.List[string]'
        for ($index = 0; $index -lt $ArgumentList.Count; $index++) {
            $arg = [string]$ArgumentList[$index]
            $mapped.Add($arg)
            if ($arg -in @('--file','--list') -and $index + 1 -lt $ArgumentList.Count) {
                $index++
                $hostPath = [System.IO.Path]::GetFullPath([string]$ArgumentList[$index])
                if (-not (Test-BackupPathWithin -Path $hostPath -Root $integrationState.RunRoot)) {
                    return [pscustomobject]@{ ExitCode = 2; Output = '' }
                }
                $sharedRoot = [System.IO.Path]::GetFullPath($integrationState.RunRoot).TrimEnd([System.IO.Path]::DirectorySeparatorChar, [System.IO.Path]::AltDirectorySeparatorChar)
                $relative = $hostPath.Substring($sharedRoot.Length).TrimStart([System.IO.Path]::DirectorySeparatorChar, [System.IO.Path]::AltDirectorySeparatorChar).Replace('\','/')
                $mapped.Add('/shared/' + $relative)
            }
        }
        $nativeOutput = @(& $integrationState.DockerPath --host $integrationState.DockerEngine.Endpoint exec $integrationState.SourceContainer $tool @($mapped.ToArray()) 2>&1)
        $nativeCode = [int]$LASTEXITCODE
        $nativeText = [string]::Join([Environment]::NewLine, @($nativeOutput | ForEach-Object { $_.ToString() }))
        if ($nativeCode -ne 0) {
            $detail = $nativeText.Trim()
            if ($detail.Length -gt 1200) { $detail = $detail.Substring($detail.Length - 1200) }
            if ([string]::IsNullOrWhiteSpace($detail)) { $detail = 'El cliente del laboratorio no devolvió diagnóstico.' }
            throw ('Herramienta PostgreSQL del laboratorio (' + $tool + ') falló con código ' + $nativeCode + ': ' + $detail)
        }
        if ($tool -eq 'psql') {
            $queryIndex = [Array]::IndexOf($mapped.ToArray(), '-c')
            if ($queryIndex -ge 0 -and $queryIndex + 1 -lt $mapped.Count -and $mapped[$queryIndex + 1] -match 'inet_server_addr\(\)') {
                $endpointResult = $nativeText.Trim()
                if ($endpointResult -notmatch '^la_exclusiva_test\|(127\.0\.0\.1|::1)\|55432\|180\d+$') {
                    throw ('La consulta de endpoint del laboratorio devolvió un resultado inesperado: ' + $endpointResult)
                }
            }
        }
        return [pscustomobject]@{ ExitCode = $nativeCode; Output = $nativeText }
    }.GetNewClosure()
    Set-BackupNativeCommandOverride -CommandRunner $runner
    $runnerInstalled = $true
    $backup = New-LaExclusivaBackupBundle -DatabaseName 'la_exclusiva_test' -DatabaseUser 'postgres' -HostName '127.0.0.1' -Port 55432 `
        -DestinationRoot $backupDirectory -ImagesDirectory $imageDirectory -ReportsDirectory $reportDirectory `
        -ConfirmDatabaseName 'la_exclusiva_test' -MaintenanceWindowConfirmed -PsqlPath $fakeTools.psql `
        -PgDumpPath $fakeTools.pg_dump -PgRestorePath $fakeTools.pg_restore
    if ($backup.Status -ne 'VALIDO') { throw 'La creación de respaldo no devolvió estado válido.' }

    $failedStage = 'verificación independiente del paquete custom'
    $verification = Test-LaExclusivaBackupBundle -BackupPath $backup.BackupPath -PgRestorePath $fakeTools.pg_restore
    if ($verification.Status -ne 'VALIDO') { throw 'El verificador independiente rechazó el paquete generado.' }
    if ($verification.Manifest.files.Count -ne 3) { throw 'El manifiesto no incluye base, imagen y PDF.' }

    $failedStage = 'restauración aislada y comprobación de datos comerciales ficticios'
    $restoreEvidence = Invoke-LaExclusivaRestoreLab -BackupPath $backup.BackupPath -DockerPath $dockerPath -ValidatedDockerEngine $dockerEngine -PostgresImage $postgresImage -EvidencePath $evidencePath
    if ($restoreEvidence.Status -ne 'APROBADA') { throw ('El laboratorio de restauración falló: ' + ($restoreEvidence.Issues -join ' ')) }

    $evidence = Get-Content -LiteralPath $evidencePath -Raw | ConvertFrom-Json
    if ($evidence.status -ne 'APROBADA' -or $evidence.cleanup.containerStopped -ne $true -or $evidence.cleanup.temporaryFilesRemoved -ne $true) {
        throw 'La evidencia de restauración o limpieza no confirma éxito completo.'
    }
    if (-not $integrationState.FixtureConfirmed) { throw 'No se confirmó la comparación exacta de importes, cantidades y relaciones del fixture.' }
    $resultStatus = 'APROBADA'
    Write-Output 'APROBADA: respaldo PostgreSQL real, archivos SHA-256, restauración aislada, V118, conteos y limpieza.'
    Write-Output 'APROBADA: tras restaurar coinciden cliente, producto, inventario, venta, nombre histórico, abono, caja y obligación general.'
} catch {
    $resultStatus = 'FALLIDA'
    Write-Output ('FALLIDA: etapa ' + $failedStage + '. ' + $_.Exception.Message)
} finally {
    if ($runnerInstalled) { Set-BackupNativeCommandOverride -CommandRunner $null }
    if ($containerStarted) {
        try { [void](Invoke-DockerChecked -Arguments @('stop','--time','5',$containerName) -Operation 'Detención del clúster fuente') }
        catch { $resultStatus = 'FALLIDA'; Write-Output 'FALLIDA: no se confirmó la detención del clúster fuente.' }
    }
    if (Test-Path -LiteralPath $runRoot -PathType Container) {
        try {
            Assert-IntegrationTreeNoLinks -Directory $runRoot
            if (-not (Test-BackupPathWithin -Path $runRoot -Root $tempBase) -or -not (Split-Path $runRoot -Leaf).StartsWith('laexclusiva-backup-integration-')) {
                throw 'La ruta de limpieza no pasó las validaciones.'
            }
            Remove-Item -LiteralPath $runRoot -Recurse -Force -ErrorAction Stop
        } catch { $resultStatus = 'FALLIDA'; Write-Output 'FALLIDA: no se confirmó la limpieza de archivos temporales.' }
    }
}
if ($resultStatus -ne 'APROBADA') { exit 1 }
exit 0
