# Temp File Cleaner

A Java program to clean temporary files from common Windows locations.

## What it cleans

Unique, existing directories from this candidate list (duplicates are merged):

1. `java.io.tmpdir` (usually the user temp folder)
2. `%TEMP%` and `%TMP%`
3. `%LOCALAPPDATA%\Temp`
4. `%SystemRoot%\Temp` (system-wide Windows temp)
5. `%SystemRoot%\Prefetch`

---

## Features

- De-duplicates target paths so the same folder is not cleaned multiple times
- Clears Windows read-only / DOS attributes before delete
- Recursive, bottom-up deletion via `Files.walkFileTree`
- Leaves root temp folders in place (only contents are removed)
- Continues on locked/permission errors and prints a summary

---

## Prerequisites

- **JDK**: Version 8 or later
- **Administrator privileges** (recommended): needed for many files under `C:\Windows\Temp` and Prefetch

---

## Setup and usage

```bash
# From the repository root
javac src/TempFileCleaner.java -d .
java TempFileCleaner
```

Prefer an elevated (Administrator) command prompt for the fullest cleanup.

---

## Why deletes used to fail

See [EXPLANATION.md](EXPLANATION.md) for a full breakdown of the original bugs and the fix.

---

## Contact

For issues or suggestions, open an issue on the repository.
