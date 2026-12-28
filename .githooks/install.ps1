# 安装 / 诊断 / 卸载共享 Git hooks。
# 用法：
#   pwsh .githooks/install.ps1              安装（设置 core.hooksPath）
#   pwsh .githooks/install.ps1 -Diagnose    只报告当前状态，不修改
#   pwsh .githooks/install.ps1 -Uninstall   恢复默认 hooks 路径
[CmdletBinding()]
param(
    [switch]$Diagnose,
    [switch]$Uninstall
)

$ErrorActionPreference = 'Stop'

if ($PSVersionTable.PSVersion.Major -lt 7) {
    Write-Host "需要 PowerShell 7，当前 $($PSVersionTable.PSVersion)。请用 pwsh 调用本脚本。" -ForegroundColor Red
    exit 2
}

$repoRoot = Split-Path -Parent $PSScriptRoot
Write-Host "仓库根：$repoRoot"

$gitProbe = & git -C $repoRoot rev-parse --git-dir 2>$null
if ($LASTEXITCODE -ne 0) {
    Write-Host '当前目录不是 Git 仓库，无法安装 hooks。' -ForegroundColor Red
    exit 2
}

$hooksDir = Join-Path $repoRoot '.githooks'
foreach ($hook in @('commit-msg', 'pre-commit', 'install.ps1')) {
    $path = Join-Path $hooksDir $hook
    if (-not (Test-Path -LiteralPath $path)) {
        Write-Host "缺少共享 hook：$hook" -ForegroundColor Red
        exit 2
    }
}

$pwshCmd = Get-Command pwsh -ErrorAction SilentlyContinue
if ($null -eq $pwshCmd) {
    Write-Host '未检测到 PowerShell 7（pwsh）。hooks 会以退出码 2 阻断提交，请先安装：' -ForegroundColor Yellow
    Write-Host '  winget install --id Microsoft.PowerShell --scope user' -ForegroundColor Yellow
}
else {
    Write-Host "PowerShell：$($pwshCmd.Source)"
}

if ($Diagnose) {
    $current = & git -C $repoRoot config --local core.hooksPath 2>$null
    if ([string]::IsNullOrWhiteSpace($current)) { $current = '（未设置，使用默认 .git/hooks）' }
    Write-Host "core.hooksPath = $current"
    exit 0
}

if ($Uninstall) {
    & git -C $repoRoot config --local --unset core.hooksPath 2>$null
    Write-Host '已恢复默认 hooks 路径（.git/hooks）。' -ForegroundColor Green
    exit 0
}

& git -C $repoRoot config --local core.hooksPath '.githooks'
if ($LASTEXITCODE -ne 0) {
    Write-Host '设置 core.hooksPath 失败。' -ForegroundColor Red
    exit 2
}

# 非 Windows 需要可执行位；Windows 由 Git for Windows 的 sh 解释器直接读取
if ($IsMacOS -or $IsLinux) {
    foreach ($hook in @('commit-msg', 'pre-commit')) {
        $path = Join-Path $hooksDir $hook
        $mode = (Get-Item -LiteralPath $path).UnixMode
        if ($mode -notmatch 'x') { chmod +x $path }
    }
}

Write-Host '已安装共享 hooks：core.hooksPath = .githooks' -ForegroundColor Green
Write-Host '验证方式：pwsh scripts/verify.ps1 precheck 与 pwsh scripts/verify.ps1 commit-msg'
Write-Host '注意：hooks 只在安装者本机生效，未安装者仍须自行运行上述预检；CI 会独立复核同一批规则。'
