# GATE-DOC-001：编号文档树、链接、导航、编码与占位词检查。
param(
    [Parameter(Mandatory = $true)][string]$RepoRoot,
    [switch]$Quiet
)

. (Join-Path $PSScriptRoot '../common.ps1')

$result = New-VerificationResult 'docs'
$docRootName = '00-项目文档'
$docRoot = Join-Path $RepoRoot $docRootName

if (-not [System.IO.Directory]::Exists($docRoot)) {
    Add-Finding $result 'DOC-000' $docRootName "文档根目录不存在"
    return $result
}

$adrLeaf = Join-Path (Join-Path $docRoot '02-架构设计') '05-架构决策'
$recordDirs = @(
    (Join-Path (Join-Path $docRoot '08-变更与治理') '01-变更记录'),
    (Join-Path (Join-Path $docRoot '08-变更与治理') '02-验证记录')
)

# ---------- DOC-001 / DOC-002 编号命名与同层唯一 ----------
$allDirs = @()
$stack = [System.Collections.Generic.Stack[string]]::new()
$stack.Push($docRoot)
while ($stack.Count -gt 0) {
    $dir = $stack.Pop()
    foreach ($sub in [System.IO.Directory]::EnumerateDirectories($dir)) {
        $allDirs += $sub
        $stack.Push($sub)
    }
}

foreach ($dir in $allDirs + @($docRoot)) {
    $name = [System.IO.Path]::GetFileName($dir)
    if ($dir -eq $docRoot) { continue }
    if ($name -notmatch '^\d{2}-') {
        Add-Finding $result 'DOC-001' (Get-RepoRelativePath $RepoRoot $dir) "目录名「$name」不符合两位编号-中文名称"
    }
    if ($name -notmatch '[\u4e00-\u9fff]') {
        Add-Finding $result 'DOC-001' (Get-RepoRelativePath $RepoRoot $dir) "目录名「$name」缺少中文名称"
    }
}

$grouped = @{}
foreach ($dir in $allDirs + @($docRoot)) {
    foreach ($file in [System.IO.Directory]::EnumerateFiles($dir)) {
        $name = [System.IO.Path]::GetFileName($file)
        $rel = Get-RepoRelativePath $RepoRoot $file
        # 变更与验证记录使用「日期-序号-中文标题.md」约定，由 GATE-REC-001 负责校验
        $isRecord = [bool]($recordDirs | Where-Object { $_ -eq $dir })
        $isAdr = ($dir -eq $adrLeaf)
        if ($isRecord) { continue }
        if ($isAdr) {
            if ($name -notmatch '^\d{4}-.+\.md$') {
                Add-Finding $result 'DOC-001' $rel "架构决策文件名「$name」不符合四位编号-中文名称.md"
            }
            elseif ($name -notmatch '[\u4e00-\u9fff]') {
                Add-Finding $result 'DOC-001' $rel "架构决策文件名「$name」缺少中文名称"
            }
        }
        elseif ($name -match '\.md$') {
            if ($name -notmatch '^\d{2}-') {
                Add-Finding $result 'DOC-001' $rel "文件名「$name」不符合两位编号-中文名称"
            }
            if ($name -notmatch '[\u4e00-\u9fff]') {
                Add-Finding $result 'DOC-001' $rel "文件名「$name」缺少中文名称"
            }
        }
        $prefixMatch = [regex]::Match($name, '^(\d+)-')
        if ($prefixMatch.Success) {
            $key = Join-Key @($dir, $prefixMatch.Groups[1].Value)
            if (-not $grouped.ContainsKey($key)) { $grouped[$key] = [System.Collections.Generic.List[string]]::new() }
            [void]$grouped[$key].Add($rel)
        }
    }
}

foreach ($key in $grouped.Keys) {
    if ($grouped[$key].Count -gt 1) {
        Add-Finding $result 'DOC-002' ($grouped[$key] -join ' , ') "同层编号重复：$($grouped[$key].Count) 个条目使用同一前缀"
    }
}

# ---------- DOC-003 Markdown 链接有效性 ----------
$mdFiles = Get-RepoFile -RepoRoot $RepoRoot -Filter '*.md'
$textExts = @('.md', '.ps1', '.json', '.yml', '.yaml', '.editorconfig', '.gitignore', '.gitattributes', '.attributes', '.txt', 'NOTICE', 'LICENSE', 'README', 'AGENTS')

function Test-IsTextFile {
    param([string]$Path)
    $name = [System.IO.Path]::GetFileName($Path)
    $ext = [System.IO.Path]::GetExtension($Path)
    if ($textExts -contains $ext) { return $true }
    if ($textExts -contains $name) { return $true }
    if ($name.StartsWith('.')) { return $true }
    if (-not $ext) { return $true }
    return $false
}

foreach ($file in $mdFiles) {
    $rel = Get-RepoRelativePath $RepoRoot $file
    $text = Read-RepoText $file
    foreach ($target in (Get-MarkdownLinkTargets $text)) {
        if ($target.StartsWith('/')) {
            Add-Finding $result 'DOC-003' $rel "链接「$target」使用仓库绝对路径，必须改为相对路径"
            continue
        }
        $baseDir = Split-Path -Parent $file
        $resolved = [System.IO.Path]::GetFullPath((Join-Path $baseDir $target))
        if (-not $resolved.StartsWith([System.IO.Path]::GetFullPath($RepoRoot), [System.StringComparison]::OrdinalIgnoreCase)) {
            Add-Finding $result 'DOC-003' $rel "链接「$target」指向仓库之外"
            continue
        }
        if (-not (Test-Path -LiteralPath $resolved)) {
            Add-Finding $result 'DOC-003' $rel "链接「$target」目标不存在"
        }
    }
    $result.Checked++
}

# ---------- DOC-004 文档导航覆盖 ----------
$navPath = Join-Path $docRoot '00-文档导航.md'
if (-not (Test-Path -LiteralPath $navPath)) {
    Add-Finding $result 'DOC-004' "$docRootName/00-文档导航.md" "缺少文档导航入口"
}
else {
    $navTargets = [System.Collections.Generic.HashSet[string]]::new([System.StringComparer]::OrdinalIgnoreCase)
    foreach ($t in (Get-MarkdownLinkTargets (Read-RepoText $navPath))) {
        $resolved = [System.IO.Path]::GetFullPath((Join-Path $docRoot $t))
        [void]$navTargets.Add($resolved)
    }
    foreach ($file in $mdFiles) {
        $relFile = Get-RepoRelativePath $RepoRoot $file
        if (-not $relFile.StartsWith("$docRootName/", [System.StringComparison]::OrdinalIgnoreCase)) { continue }
        if ($file -eq $navPath) { continue }
        $skip = $false
        foreach ($rd in $recordDirs) {
            if ((Split-Path -Parent $file) -eq $rd) { $skip = $true; break }
        }
        if ($skip) { continue }
        if (-not $navTargets.Contains([System.IO.Path]::GetFullPath($file))) {
            Add-Finding $result 'DOC-004' $relFile "未被 00-文档导航.md 收录"
        }
    }
    $result.Checked++
}

# ---------- DOC-005 编码、换行、末尾换行 ----------
foreach ($file in (Get-RepoAllFile $RepoRoot)) {
    if (-not (Test-IsTextFile $file)) { continue }
    $rel = Get-RepoRelativePath $RepoRoot $file
    $result.Checked++
    if (-not (Test-Utf8NoBom $file)) {
        Add-Finding $result 'DOC-005' $rel "含 UTF-8 BOM，与 .editorconfig 约定不一致"
    }
    $bytes = [System.IO.File]::ReadAllBytes($file)
    if ($bytes -contains 13) {
        Add-Finding $result 'DOC-005' $rel "含 CR 字符（CRLF），仓库统一按 LF 落盘"
    }
    if ($bytes.Length -gt 0 -and $bytes[-1] -ne 10) {
        Add-Finding $result 'DOC-005' $rel "文件末尾缺少换行"
    }
}

# ---------- DOC-006 占位词 ----------
foreach ($file in $mdFiles) {
    $rel = Get-RepoRelativePath $RepoRoot $file
    $hits = Select-PlaceholderHit (Read-RepoText $file)
    foreach ($h in $hits) {
        Add-Finding $result 'DOC-006' $rel "出现占位词「$h」，规则文档必须给出可执行内容或明确标注待落地里程碑"
    }
}

if (-not $Quiet) { Write-FindingLines $result $RepoRoot }
return $result
