# GATE-CMT-001：中文提交信息规范检查。
# 三种输入方式：-File（hooks 校验单个消息文件）、-Revision（校验单个提交）、-Range（校验区间内全部提交）。
param(
    [Parameter(Mandatory = $true)][string]$RepoRoot,
    [string]$File,
    [string]$Revision,
    [string]$Range,
    [switch]$Quiet
)

. (Join-Path $PSScriptRoot '../common.ps1')

$script:Types = @($script:CommitTypes)
$script:BodyMarkers = @($script:CommitBodyMarkers)

$result = New-VerificationResult 'commit-msg'
$subjectPattern = "^($($script:Types -join '|'))\(([^()\s]+)\)[:：]\s*\S"

$chgDir = Join-Path (Join-Path (Join-Path $RepoRoot '00-项目文档') '08-变更与治理') '01-变更记录'
$chgIds = [System.Collections.Generic.HashSet[string]]::new([System.StringComparer]::OrdinalIgnoreCase)
if ([System.IO.Directory]::Exists($chgDir)) {
    foreach ($f in [System.IO.Directory]::EnumerateFiles($chgDir, '*.md')) {
        $m = [regex]::Match([System.IO.Path]::GetFileName($f), '^(\d{4})-(\d{2})-(\d{2})-(\d{3})-.+\.md$')
        if ($m.Success) { [void]$chgIds.Add("CHG-$($m.Groups[1].Value)$($m.Groups[2].Value)$($m.Groups[3].Value)-$($m.Groups[4].Value)") }
    }
}

function Test-CommitMessage {
    param([string]$Message, [string]$Label, [object]$Result)

    $lines = @($Message -split "`n" | ForEach-Object { $_.TrimEnd() })
    $subject = ''
    foreach ($l in $lines) {
        if ([string]::IsNullOrWhiteSpace($l)) { continue }
        $subject = $l
        break
    }
    if ([string]::IsNullOrWhiteSpace($subject)) {
        Add-Finding $result 'CMT-001' $Label '提交信息为空'
        return
    }

    # 合并与回退提交按 Git 默认格式放行
    if ($subject -match '^(Merge|Revert)\s') { return }

    $typeMatch = [regex]::Match($subject, $subjectPattern)
    if (-not $typeMatch.Success) {
        Add-Finding $result 'CMT-001' $Label "主题「$subject」不符合 类型(模块)：摘要；类型白名单：$($script:Types -join '、')"
    }
    elseif ($subject.Length -gt 72) {
        Add-Finding $result 'CMT-002' $Label "主题长度 $($subject.Length) 超过 72 字符"
    }

    $bodyLines = $lines | Where-Object { $_ -ne $subject }
    $body = ($bodyLines -join "`n")
    $missing = @()
    foreach ($marker in $script:BodyMarkers) {
        if ($body -notmatch ('(?m)^' + [regex]::Escape($marker))) { $missing += $marker }
    }
    if ($missing.Count -gt 0) {
        Add-Finding $result 'CMT-003' $Label "缺少正文段落标题：$($missing -join '、')"
    }

    $chgMatch = [regex]::Match($body, '(?m)^变更记录：\s*(CHG-\d{8}-\d{3})\s*$')
    if (-not $chgMatch.Success) {
        if ($body -match '(?m)^变更记录：') {
            Add-Finding $result 'CMT-004' $Label "变更记录段落必须只填写 CHG-YYYYMMDD-NNN 形式的编号"
        }
    }
    elseif (-not $chgIds.Contains($chgMatch.Groups[1].Value)) {
        Add-Finding $result 'CMT-004' $Label "提交引用的 $($chgMatch.Groups[1].Value) 在 01-变更记录 中不存在对应文件"
    }

    if ($body -match 'CI\s*通过' -and $body -notmatch 'CI\s*待执行') {
        # 提交时 CI 尚未运行，不得预填通过结论
        Add-Finding $result 'CMT-005' $Label "提交信息不得预先声明「CI 通过」，应写「CI 待执行」并由验证记录关联结果"
    }

    $result.Checked++
}

$messages = [System.Collections.Generic.List[object]]::new()

if ($File) {
    if (-not (Test-Path -LiteralPath $File)) {
        Add-Finding $result 'CMT-000' $File '提交信息文件不存在'
        return $result
    }
    $messages.Add([pscustomobject]@{ Label = (Split-Path -Leaf $File); Text = (Read-RepoText $File) })
}
elseif (-not (Test-GitAvailable $RepoRoot)) {
    Add-Finding $result 'CMT-000' $RepoRoot '当前目录不是 Git 仓库，无法读取提交历史'
    return $result
}
else {
    $revs = @()
    if ($Revision) { $revs = @($Revision) }
    elseif ($Range) {
        $listed = Invoke-GitText -RepoRoot $RepoRoot -Arguments @('rev-list', '--no-merges', $Range)
        if ($null -eq $listed) {
            Add-Finding $result 'CMT-000' $Range "无法解析提交区间 $Range"
            return $result
        }
        $revs = @($listed -split "`n" | Where-Object { $_ })
    }
    else {
        $head = Invoke-GitText -RepoRoot $RepoRoot -Arguments @('rev-parse', '--verify', 'HEAD')
        if (-not $head) {
            if (-not $Quiet) { Write-Host '  [跳过] 仓库尚无提交，提交信息检查在首个提交后生效' -ForegroundColor DarkYellow }
            $result.Skipped = 1
            return $result
        }
        $revs = @($head)
    }
    foreach ($rev in $revs) {
        $text = Invoke-GitText -RepoRoot $RepoRoot -Arguments @('show', '-s', '--format=%B', $rev)
        if ($null -eq $text) { continue }
        $short = Invoke-GitText -RepoRoot $RepoRoot -Arguments @('rev-parse', '--short', $rev)
        $messages.Add([pscustomobject]@{ Label = "commit $short"; Text = $text })
    }
}

foreach ($m in $messages) { Test-CommitMessage -Message $m.Text -Label $m.Label -Result $result }

if (-not $Quiet) { Write-FindingLines $result $RepoRoot }
return $result
