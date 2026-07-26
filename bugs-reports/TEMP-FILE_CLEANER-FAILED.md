# Why the Temp File Cleaner Failed (and How It Was Fixed)

## The problem

The original program appeared to run successfully — it printed "Cleaning ..." for each path and sometimes logged individual deletes — but **many temporary files and folders were left behind**. Users reasonably expected a full cleanup of Windows temp locations; the tool only partially delivered that.

This document explains the root causes and why the fix was implemented the way it was.

---

## Root causes

### 1. The same folder was cleaned three times; a critical folder was never cleaned

On a typical Windows machine:

| Source | Typical value |
|--------|----------------|
| `System.getProperty("java.io.tmpdir")` | `C:\Users\<you>\AppData\Local\Temp` |
| `%TEMP%` | `C:\Users\<you>\AppData\Local\Temp` |
| `%TMP%` | `C:\Users\<you>\AppData\Local\Temp` |

The original code treated these as three separate targets:

```java
deleteFilesInDirectory(tempDir);   // user temp
deleteFilesInDirectory(userTemp);  // same path again
deleteFilesInDirectory(systemTemp);// same path again
```

So the **user** temp directory was walked repeatedly, while **`C:\Windows\Temp`** (the real system-wide temp folder) was never added unless `%TMP%` happened to point there (it usually does not).

**Fix:** Collect all candidate paths, normalize them with `getCanonicalPath()`, and store them in a `LinkedHashSet` so each physical directory is cleaned exactly once. Explicitly add:

- `%LOCALAPPDATA%\Temp`
- `%SystemRoot%\Temp`
- `%SystemRoot%\Prefetch`

---

### 2. Read-only (and related DOS) attributes blocked deletion

Many files under Temp / Prefetch are marked **read-only** or have DOS attributes that cause `File.delete()` to return `false` without a useful exception. The original code only did:

```java
if (file.delete()) { ... } else { System.out.println("Failed to delete: ..."); }
```

It never cleared the read-only flag, so those files always failed.

**Fix:** Before every delete, clear Windows DOS attributes via `DosFileAttributeView`:

- `setReadOnly(false)`
- best-effort `setSystem(false)`
- fallback `File.setWritable(true)`

Then delete with `Files.delete(path)`, which surfaces real `IOException`s instead of a silent boolean.

---

### 3. Recursive cleanup was incomplete and order-sensitive

The original recursion:

1. Listed children with `listFiles()`
2. Deleted files
3. Recursed into subdirectories
4. Tried `file.delete()` on the subdirectory

Problems with that approach:

- If **any** child failed (locked file, permission), the parent directory delete failed and was barely reported (no message when directory delete failed).
- `listFiles()` returns `null` on access errors; the code skipped the whole tree quietly in some cases.
- There was no structured bottom-up walk, so nested trees were fragile.

**Fix:** Use `Files.walkFileTree` with a `SimpleFileVisitor`:

- `visitFile` — delete each file after clearing attributes
- `postVisitDirectory` — delete directories **after** their contents (bottom-up)
- **Never delete the root** temp folder itself (only its contents), so Windows keeps a valid TEMP location
- On `visitFileFailed`, log and **continue** so one locked file does not abort the whole clean

---

### 4. Locked / in-use files looked like a total failure of the tool

Even a correct cleaner cannot delete files held open by Chrome, OneDrive, antivirus, installers, etc. The original program had no counters, so users could not tell “cleaned 2,000 files, 40 still locked” from “did nothing.”

**Fix:** Track and print a summary:

- Files deleted  
- Directories removed  
- Failed because locked / access denied  
- Failed for other reasons  

Plus a short note that re-running as **Administrator** helps for `C:\Windows\Temp` and Prefetch, and that closing apps frees locked files.

---

### 5. Null / missing environment variables

If `SystemRoot` was missing, Prefetch became the string `"null\Prefetch"`. Missing dirs only printed a message after a failed `exists()` check with a confusing path.

**Fix:** Validate env vars (`SystemRoot` / `WINDIR`, `LOCALAPPDATA`, etc.), skip blank paths, and report “Skipping missing directory” with the real path.

---

## Why this approach (design choices)

| Choice | Rationale |
|--------|-----------|
| `java.nio.file` + `walkFileTree` | Reliable bottom-up traversal, better errors than `File.delete()` boolean |
| Canonical path de-duplication | Avoids triple work and makes logging honest |
| Explicit `Windows\Temp` + Prefetch | Matches what users mean by “clear all temp files” on Windows |
| Clear DOS read-only before delete | Fixes the most common *code* reason deletes fail on Windows |
| Keep root temp dirs | Deleting `%TEMP%` itself can break apps mid-session |
| Continue on errors | One locked file must not stop cleaning thousands of others |
| Summary counters | Makes partial success visible and actionable |
| No native “delete on reboot” API | Keeps the tool pure Java, portable enough for JDK 8+ style APIs used here, and safe without installing extra libs. Locked files remain a documented OS limitation. |

---

## What still cannot be deleted (expected)

These are **not** bugs in the cleaner:

1. Files locked by running processes  
2. Files requiring elevation when the program is not run as Administrator  
3. TrustedInstaller-owned system files under Prefetch / Windows\Temp in locked-down environments  

For maximum cleanup: close heavy apps → run the tool from an **elevated** command prompt → optionally reboot and run again for files that were in use.

---

## How to verify

```bash
# Compile
javac src/TempFileCleaner.java -d .

# Run (prefer Administrator on Windows)
java TempFileCleaner
```

You should see:

1. A list of **unique** target directories (no duplicates)  
2. Per-file / per-directory delete lines  
3. A **summary** with counts of deleted vs locked/failed  

---

## Files changed

- `src/TempFileCleaner.java` — full rewrite of collection + deletion logic  
- `EXPLANATION.md` — this document  
- `README.md` — usage and behavior notes aligned with the fix  
