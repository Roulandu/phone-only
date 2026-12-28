# GATE-MOD-001：机器可读模块清单与代码归属一致性检查。
param(
    [Parameter(Mandatory = $true)][string]$RepoRoot,
    [switch]$Quiet
)

. (Join-Path $PSScriptRoot '../common.ps1')

$result = New-VerificationResult 'manifest'
$manifestPath = Join-Path $RepoRoot 'modules.json'
$regIndexPath = Join-Path (Join-Path $RepoRoot '00-项目文档') '06-测试与质量/02-回归场景与用例索引.md'

if (-not (Test-Path -LiteralPath $manifestPath)) {
    Add-Finding $result 'MOD-000' 'modules.json' '模块清单不存在，无法执行归属与依赖校验'
    return $result
}

try {
    $manifest = (Read-RepoText $manifestPath) | ConvertFrom-Json
}
catch {
    Add-Finding $result 'MOD-000' 'modules.json' "模块清单不是合法 JSON：$($_.Exception.Message)"
    return $result
}

if ($manifest.schemaVersion -ne 1) {
    Add-Finding $result 'MOD-000' 'modules.json' "schemaVersion 期望 1，实际 $($manifest.schemaVersion)"
}
$modules = @($manifest.modules)
if ($modules.Count -eq 0) {
    Add-Finding $result 'MOD-000' 'modules.json' 'modules 为空，清单必须声明实际主要模块'
    return $result
}

$regIds = [System.Collections.Generic.HashSet[string]]::new([System.StringComparer]::OrdinalIgnoreCase)
$declaresTests = [bool](@($modules | Where-Object { @($_.requiredTests).Count -gt 0 }))
if (Test-Path -LiteralPath $regIndexPath) {
    foreach ($m in [regex]::Matches((Read-RepoText $regIndexPath), 'REG-\d{3}')) { [void]$regIds.Add($m.Value) }
}
elseif ($declaresTests) {
    Add-Finding $result 'MOD-006' (Get-RepoRelativePath $RepoRoot $regIndexPath) '回归用例索引不存在，无法核对必跑测试编号'
}

$chgDir = Join-Path (Join-Path (Join-Path $RepoRoot '00-项目文档') '08-变更与治理') '01-变更记录'
$chgIds = [System.Collections.Generic.HashSet[string]]::new([System.StringComparer]::OrdinalIgnoreCase)
if ([System.IO.Directory]::Exists($chgDir)) {
    foreach ($f in [System.IO.Directory]::EnumerateFiles($chgDir, '*.md')) {
        $m = [regex]::Match([System.IO.Path]::GetFileName($f), '^(\d{4})-(\d{2})-(\d{2})-(\d{3})-.+\.md$')
        if ($m.Success) { [void]$chgIds.Add("CHG-$($m.Groups[1].Value)$($m.Groups[2].Value)$($m.Groups[3].Value)-$($m.Groups[4].Value)") }
    }
}

$ids = @{}
$names = @{}
$declaredIds = @{}
foreach ($m in $modules) { $declaredIds[[string]$m.id] = $true }
$ownedPrefixes = [System.Collections.Generic.List[string]]::new()

foreach ($mod in $modules) {
    $result.Checked++
    $mid = [string]$mod.id
    if ($mid -notmatch '^MOD-\d{3}$') {
        Add-Finding $result 'MOD-001' 'modules.json' "$mid 编号格式必须为 MOD-NNN"
    }
    if ($ids.ContainsKey($mid)) {
        Add-Finding $result 'MOD-001' 'modules.json' "模块编号 $mid 重复"
    }
    $ids[$mid] = $mod
    if ([string]$mod.name -notmatch '^[a-z][a-z0-9-]*$') {
        Add-Finding $result 'MOD-001' "$mid" "名称「$($mod.name)」必须为小写 kebab-case"
    }
    if ($names.ContainsKey([string]$mod.name)) {
        Add-Finding $result 'MOD-001' "$mid" "名称「$($mod.name)」与 $($names[[string]$mod.name]) 重复"
    }
    $names[[string]$mod.name] = $mid

    foreach ($field in @('responsibility', 'owner', 'milestone', 'status')) {
        if ([string]::IsNullOrWhiteSpace([string]$mod.$field)) {
            Add-Finding $result 'MOD-001' "$mid" "缺少必填字段 $field"
        }
    }
    if ([string]$mod.status -notin @('active', 'planned')) {
        Add-Finding $result 'MOD-001' "$mid" "status 只能是 active 或 planned，实际「$($mod.status)」"
    }
    if ([string]$mod.milestone -notmatch '^M\d$') {
        Add-Finding $result 'MOD-010' "$mid" "milestone 必须形如 M0..M3，实际「$($mod.milestone)」"
    }
    if (@($mod.forbidden).Count -eq 0) {
        Add-Finding $result 'MOD-011' "$mid" 'forbidden 为空：每个模块必须声明禁止事项，否则边界约束无法执行'
    }

    $paths = @($mod.paths)
    if ($paths.Count -eq 0) {
        Add-Finding $result 'MOD-003' "$mid" 'paths 为空，无法执行归属校验'
    }
    foreach ($p in $paths) {
        $full = Join-Path $RepoRoot ($p -replace '/', [System.IO.Path]::DirectorySeparatorChar)
        $exists = Test-Path -LiteralPath $full
        if ([string]$mod.status -eq 'planned' -and $exists) {
            Add-Finding $result 'MOD-003' $p "$mid 声明为 planned，但路径已存在；先更新清单再落代码"
        }
        if ([string]$mod.status -eq 'active' -and -not $exists) {
            Add-Finding $result 'MOD-003' $p "$mid 声明为 active，但路径不存在"
        }
        if ($exists) { [void]$ownedPrefixes.Add(($p -replace '\\', '/').TrimEnd('/')) }
    }

    foreach ($d in @($mod.docs)) {
        if (-not (Test-Path -LiteralPath (Join-Path $RepoRoot ($d -replace '/', [System.IO.Path]::DirectorySeparatorChar)))) {
            Add-Finding $result 'MOD-004' "$mid" "关联文档不存在：$d"
        }
    }
    foreach ($e in @($mod.publicEntry)) {
        if ([string]::IsNullOrWhiteSpace($e)) {
            Add-Finding $result 'MOD-004' "$mid" 'publicEntry 含空条目'
            continue
        }
        if ([string]$mod.status -eq 'active') {
            if (-not (Test-Path -LiteralPath (Join-Path $RepoRoot ($e -replace '/', [System.IO.Path]::DirectorySeparatorChar)))) {
                Add-Finding $result 'MOD-009' "$mid" "active 模块的公开入口不存在：$e"
            }
        }
    }

    foreach ($dep in @($mod.allowedDependencies)) {
        if (-not $declaredIds.ContainsKey($dep)) {
            Add-Finding $result 'MOD-005' "$mid" "allowedDependencies 引用了未声明的模块 $dep"
        }
        if ($dep -eq $mid) {
            Add-Finding $result 'MOD-005' "$mid" 'allowedDependencies 不得包含自身'
        }
    }

    $tests = @($mod.requiredTests)
    if ($tests.Count -gt 0) {
        foreach ($t in $tests) {
            if ($t -notmatch '^REG-\d{3}$') {
                Add-Finding $result 'MOD-006' "$mid" "必跑测试标识 $t 不符合 REG-NNN"
                continue
            }
            if ($regIds.Count -gt 0 -and -not $regIds.Contains($t)) {
                Add-Finding $result 'MOD-006' "$mid" "必跑测试 $t 未登记在回归场景与用例索引中"
            }
        }
    }
    elseif ([string]::IsNullOrWhiteSpace([string]$mod.selfTest)) {
        Add-Finding $result 'MOD-006' "$mid" 'requiredTests 为空时必须提供 selfTest 入口，否则该模块没有可执行验证'
    }

    foreach ($c in @($mod.changeRefs)) {
        if ($c -notmatch '^CHG-\d{8}-\d{3}$') {
            Add-Finding $result 'MOD-007' "$mid" "关联变更 $c 格式非法"
            continue
        }
        if (-not $chgIds.Contains($c)) {
            Add-Finding $result 'MOD-007' "$mid" "关联变更 $c 在 01-变更记录 中不存在"
        }
    }
}

# ---------- MOD-008 源码归属与模型资产 ----------
$allFiles = Get-RepoAllFile $RepoRoot
foreach ($file in $allFiles) {
    $rel = Get-RepoRelativePath $RepoRoot $file
    $ext = [System.IO.Path]::GetExtension($file).ToLowerInvariant()
    if ($script:ModelExts -contains $ext) {
        Add-Finding $result 'MOD-008' $rel '模型权重资产不得入库，必须由用户侧载'
        continue
    }
    $length = (New-Object System.IO.FileInfo($file)).Length
    if ($length -gt $script:MaxFileBytes) {
        Add-Finding $result 'MOD-008' $rel "文件 $([math]::Round($length/1MB,1))MB 超过 $([math]::Round($script:MaxFileBytes/1MB,0))MB 上限"
        continue
    }
    if ($script:SourceExts -notcontains $ext) { continue }
    $owned = $false
    foreach ($prefix in $ownedPrefixes) {
        if ($rel -eq $prefix -or $rel.StartsWith($prefix + '/', [System.StringComparison]::OrdinalIgnoreCase)) { $owned = $true; break }
    }
    if (-not $owned) {
        Add-Finding $result 'MOD-008' $rel "源码未归属任何模块：先在 modules.json 登记模块与路径（先改清单，再写代码）"
    }
}

if (-not $Quiet) { Write-FindingLines $result $RepoRoot }
return $result
