$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot

function Check-Exit([string]$Step) {
    if ($LASTEXITCODE -ne 0) { throw "$Step failed (exit $LASTEXITCODE)." }
}

docker volume inspect shooter-lakehouse_minio-data shooter-lakehouse_catalog-data | Out-Null
Check-Exit 'Existing database volumes'

$output = Split-Path -Parent $PSScriptRoot
$zip = Join-Path $output 'shooter-lakehouse-ready.zip'
if (Test-Path $zip) { throw "Move the existing archive before exporting: $zip" }

$stage = Join-Path ([System.IO.Path]::GetTempPath()) ("shooter-delivery-" + [guid]::NewGuid())
$source = Join-Path $stage 'project'
$tar = Join-Path $stage 'project.tar'

New-Item -ItemType Directory -Path $source -Force | Out-Null

try {
    # Use tracked project files only. Do not include .git, secrets, or IDE caches.
    git archive --format=tar "--output=$tar" HEAD
    Check-Exit 'Git archive'
    tar -xf $tar -C $source
    Check-Exit 'Extract project'
    if (!(Test-Path (Join-Path $source 'snapshot.py'))) {
        throw 'Update the project from GitHub before running this script.'
    }

    # Stop all database writers, but preserve all existing data.
    docker compose --profile tools stop
    Check-Exit 'Stop services'

    # Read both volumes without changing them.
    docker run --rm `
        --mount "type=bind,source=$source,target=/project,readonly" `
        --mount "type=bind,source=$output,target=/out" `
        --mount "type=volume,source=shooter-lakehouse_minio-data,target=/snapshot/s3,readonly" `
        --mount "type=volume,source=shooter-lakehouse_catalog-data,target=/snapshot/catalog,readonly" `
        python:3.12-slim python /project/snapshot.py pack
    Check-Exit 'Create delivery ZIP'

    Write-Host "Ready archive: $zip"
}
finally {
    Remove-Item -LiteralPath $stage -Recurse -Force
}
