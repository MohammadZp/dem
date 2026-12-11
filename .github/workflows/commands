Yes. On Windows, you can use **PowerShell** to append the contents of all files in the current directory into a single `.txt` file.

### **1. PowerShell (recommended)**

Run this in the current directory:

```
Get-ChildItem -File -Recurse |
    Where-Object { $_.Name -ne "all-files.txt" } |
    ForEach-Object {
        "`n`n========== $($_.FullName) ==========`n" |
            Out-File all-files.txt -Append -Encoding utf8

        Get-Content $_.FullName -Raw |
            Out-File all-files.txt -Append -Encoding utf8
    }
```

Output: `all-files.txt`

### **2. CMD (simple alternative)**

For files in the current directory only (non-recursive):

```
(for %f in (*) do @(
    echo.
    echo ========== %f ==========
    type "%f"
)) > all-files.txt
```

### **3. My recommended version for source code**

If you're collecting Java project files for a code review, use:

```
Get-ChildItem -Recurse -File -Include *.java,*.xml,*.yml,*.yaml,*.properties,*.sql |
    ForEach-Object {
        Add-Content all-files.txt "`n`n// ===== $($_.FullName) ====="
        Get-Content $_.FullName -Raw | Add-Content all-files.txt
    }
```

This:

- Recursively collects files.
- Includes their paths as separators.
- Supports common Java project file types.
- Produces one consolidated text file.

**Tip:** Exclude `target`, `.git`, `build`, and `node_modules` directories if you're collecting a large project.
