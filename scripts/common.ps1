# 统一验证入口的公共库。所有检查项脚本点源（dot-source）本文件。
# 约束：只使用跨平台 cmdlet 与 .NET 静态方法，确保 Windows 本机与 CI ubuntu-latest 行为一致。
# 退出码约定：0 通过，1 规则违规，2 环境或用法错误。

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$script:SourceExts = @(
    '.kt', '.kts', '.java', '.cpp', '.cc', '.c', '.h', '.hpp',
    '.py', '.ps1', '.sh', '.gradle', '.xml', '.json', '.yml', '.yaml',
    '.aidl', '.rs', '.go'
)
$script:ModelExts = @('.gguf', '.ggml', '.mnn', '.onnx', '.tflite', '.safetensors', '.task')
$script:ExcludeDirs = @('.git', '.gradle', '.idea', 'build', 'out', 'reports', 'precheck', '.cxx', 'node_modules')
$script:PlaceholderWords = @('TODO', 'FIXME', '待补充', '<占位>')
$script:MaxFileBytes = 20MB

# 变更记录与验证记录的结构事实源：check-records 与 selftest 共用，避免两处漂移
$script:ChangeHeadings = @(
    '背景、问题和目标',
    '可观察可验证的验收条件',
    '影响模块、依赖方、接口、数据、平台与历史能力，以及必须保持的业务行为',
    '方案、主要修改及必要取舍',
    '计划验证项、已执行命令与证据位置、仍待执行的检查',
    '每项必须保持行为对应的测试或验收证据与后续必跑检查',
    '文档影响',
    '兼容、迁移、发布及回滚影响',
    '技术债、例外和处理条件',
    '验收状态与适用范围',
    '关键变更决策与交接'
)
$script:VerificationMarkers = @('变更编号', '被验证提交 SHA', '执行的命令', '工作目录', '退出码', '结论')
$script:CommitTypes = @('新增', '修复', '文档', '重构', '测试', '构建', '门禁', '配置', '发布', '性能', '样式', '数据')
$script:CommitBodyMarkers = @('原因：', '修改范围：', '主要修改：', '验证：', '防回归：', '变更记录：')


function Get-RepoRootPath {
    # 本文件位于 <root>/scripts/common.ps1
    return (Split-Path -Parent $PSScriptRoot)
}

function Join-Key {
    param([string[]]$Parts)
    return ($Parts -join '`')
}

function Get-RepoRelativePath {
    param([string]$RepoRoot, [string]$FullPath)
    $root = $FullPath.Trim()
    $prefix = $RepoRoot.TrimEnd('\', '/')
    if ($root.StartsWith($prefix, [System.StringComparison]::OrdinalIgnoreCase)) {
        $root = $root.Substring($prefix.Length)
    }
    $root = $root.TrimStart('\', '/') -replace '\\', '/'
    return $root
}

function Get-RepoFile {
    <#
    .SYNOPSIS
    列出仓库内受检文件，跳过 .git 与构建产物目录。
    #>
    param([string]$RepoRoot, [string]$Filter = '*')
    $results = [System.Collections.Generic.List[string]]::new()
    $stack = [System.Collections.Generic.Stack[string]]::new()
    $stack.Push($RepoRoot)
    while ($stack.Count -gt 0) {
        $dir = $stack.Pop()
        foreach ($sub in [System.IO.Directory]::EnumerateDirectories($dir)) {
            $name = [System.IO.Path]::GetFileName($sub)
            if ($script:ExcludeDirs -contains $name) { continue }
            if ($name -like '.*' -and $name -ne '.githooks' -and $name -ne '.github') { continue }
            $stack.Push($sub)
        }
        foreach ($file in [System.IO.Directory]::EnumerateFiles($dir, $Filter)) {
            $name = [System.IO.Path]::GetFileName($file)
            if ($script:ExcludeDirs -contains $name) { continue }
            $results.Add($file)
        }
    }
    return $results
}

function Get-RepoAllFile {
    param([string]$RepoRoot)
    return Get-RepoFile -RepoRoot $RepoRoot -Filter '*'
}

function Read-RepoText {
    param([string]$Path)
    return [System.IO.File]::ReadAllText($Path, [System.Text.Encoding]::UTF8)
}

function Test-Utf8NoBom {
    param([string]$Path)
    $bytes = [System.IO.File]::ReadAllBytes($Path)
    if ($bytes.Length -ge 3 -and $bytes[0] -eq 0xEF -and $bytes[1] -eq 0xBB -and $bytes[2] -eq 0xBF) { return $false }
    return $true
}

function New-VerificationResult {
    param([string]$Name)
    return [pscustomobject]@{
        Name     = $Name
        Findings = [System.Collections.Generic.List[object]]::new()
        Checked  = 0
        Skipped  = 0
    }
}

function Add-Finding {
    param(
        [Parameter(Mandatory = $true)][psobject]$Result,
        [Parameter(Mandatory = $true)][string]$Rule,
        [Parameter(Mandatory = $true)][string]$Path,
        [Parameter(Mandatory = $true)][string]$Message
    )
    [void]$Result.Findings.Add([pscustomobject]@{
        Rule    = $Rule
        Path    = $Path
        Message = $Message
        Level   = 'block'
    })
}

function Get-MarkdownLinkTargets {
    <#
    .SYNOPSIS
    提取 Markdown 中的相对链接目标，跳过代码围栏、行内代码、锚点与外部 URL。
    #>
    param([string]$Text)
    $targets = [System.Collections.Generic.List[string]]::new()
    $inFence = $false
    foreach ($line in $Text -split "`n") {
        $trim = $line.TrimEnd()
        if ($trim -match '^\s*```') { $inFence = -not $inFence; continue }
        if ($inFence) { continue }
        foreach ($m in [regex]::Matches($trim, '\[[^\]]*\]\(([^)\s]+)(?:\s+"[^"]*")?\)')) {
            $t = $m.Groups[1].Value
            if ($t -match '^(https?:|mailto:|ftp:|#)') { continue }
            if ($t.StartsWith('/')) { [void]$targets.Add("/$t"); continue }
            $t = $t -replace '#.*$', ''
            if ([string]::IsNullOrWhiteSpace($t)) { continue }
            [void]$targets.Add($t)
        }
    }
    return $targets
}

function Remove-CodeFences {
    param([string]$Text)
    # 代码围栏内的内容是示例或命令原文，不参与仓库级引用与占位词判定
    $kept = [System.Collections.Generic.List[string]]::new()
    $inFence = $false
    foreach ($line in ($Text -split "`n")) {
        if ($line.TrimEnd() -match '^\s*```') { $inFence = -not $inFence; continue }
        if ($inFence) { continue }
        $kept.Add($line)
    }
    return ($kept -join "`n")
}

function Select-PlaceholderHit {
    param([string]$Text)
    # 先剔除代码围栏，再剔除行内代码（视为在陈述规则本身）
    $scan = [regex]::Replace((Remove-CodeFences $Text), '`[^`\r\n]*`', '')
    $hits = [System.Collections.Generic.List[string]]::new()
    foreach ($w in $script:PlaceholderWords) {
        $pattern = [regex]::Escape($w)
        if ($w -eq 'TODO' -or $w -eq 'FIXME') { $pattern = "\b$w\b" }
        if ([regex]::IsMatch($scan, $pattern, [System.Text.RegularExpressions.RegexOptions]::IgnoreCase)) {
            $hits.Add($w)
        }
    }
    return $hits
}

function Write-VerificationReport {
    param(
        [string]$RepoRoot,
        [string]$Command,
        [object[]]$Results,
        [int]$ExitCode,
        [string[]]$ExecutedCommands
    )
    $dir = Join-Path $RepoRoot 'reports'
    if (-not [System.IO.Directory]::Exists($dir)) { [void][System.IO.Directory]::CreateDirectory($dir) }
    $sha = Invoke-GitText -RepoRoot $RepoRoot -Arguments @('rev-parse', 'HEAD')
    if ([string]::IsNullOrWhiteSpace($sha)) { $sha = 'no-commits-yet' }
    $payload = [ordered]@{
        tool             = 'phone-only-verify'
        toolVersion      = [string]$PSVersionTable.PSVersion
        platform         = "$([System.Environment]::OSVersion.Platform)/pwsh"
        command          = $Command
        workingDirectory = $RepoRoot
        repositorySha    = $sha
        startedAt        = $null
        finishedAt       = (Get-Date).ToString('o')
        exitCode         = $ExitCode
        commandsExecuted = $ExecutedCommands
        totals           = [ordered]@{
            findings = ($Results | ForEach-Object { $_.Findings.Count } | Measure-Object -Sum).Sum
            checked  = ($Results | ForEach-Object { $_.Checked }  | Measure-Object -Sum).Sum
            skipped  = ($Results | ForEach-Object { $_.Skipped }  | Measure-Object -Sum).Sum
        }
        checks           = @($Results | ForEach-Object {
            [ordered]@{
                name     = $_.Name
                findings = @($_.Findings | ForEach-Object {
                    [ordered]@{ rule = $_.Rule; path = $_.Path; message = $_.Message; level = $_.Level }
                })
                checked  = $_.Checked
                skipped  = $_.Skipped
                passed   = ($_.Findings.Count -eq 0)
            }
        })
    }
    $json = ($payload | ConvertTo-Json -Depth 8)
    $target = Join-Path $dir "verify-$Command.json"
    [System.IO.File]::WriteAllText($target, $json, (New-Object System.Text.UTF8Encoding($false)))
    return $target
}

function Invoke-GitText {
    param([string]$RepoRoot, [string[]]$Arguments)
    try {
        $out = & git -C $RepoRoot @Arguments 2>$null
        if ($LASTEXITCODE -ne 0) { return $null }
        return ($out -join "`n").Trim()
    } catch {
        return $null
    }
}

function Write-Section {
    param([string]$Text)
    Write-Host ''
    Write-Host "== $Text" -ForegroundColor Cyan
}

function Write-FindingLines {
    param([object]$Result, [string]$RepoRoot)
    if ($Result.Findings.Count -eq 0) {
        Write-Host ("  [通过] {0}（检查 {1} 项）" -f $Result.Name, $Result.Checked) -ForegroundColor Green
        return
    }
    foreach ($f in $Result.Findings) {
        Write-Host ("  [违规] {0} {1} :: {2}" -f $f.Rule, $f.Path, $f.Message) -ForegroundColor Red
    }
}

function Test-GitAvailable {
    param([string]$RepoRoot)
    $probe = Invoke-GitText -RepoRoot $RepoRoot -Arguments @('rev-parse', '--git-dir')
    return [bool]$probe
}
