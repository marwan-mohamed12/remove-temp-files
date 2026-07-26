import java.io.File;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.DosFileAttributeView;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Cleans temporary files from common Windows temp locations.
 * <p>
 * Fixes several issues that prevented the original program from actually
 * clearing most temp files: duplicate target paths, missing system temp,
 * read-only attributes, and incomplete recursive directory removal.
 */
public class TempFileCleaner {

    private static int deletedFiles = 0;
    private static int deletedDirs = 0;
    private static int failedDeletes = 0;
    private static int skippedLocked = 0;

    public static void main(String[] args) {
        Set<String> directories = collectUniqueTempDirectories();

        if (directories.isEmpty()) {
            System.out.println("No temp directories found to clean.");
            return;
        }

        System.out.println("Temp File Cleaner");
        System.out.println("=================");
        System.out.println("Targets (" + directories.size() + " unique directories):");
        for (String dir : directories) {
            System.out.println("  - " + dir);
        }
        System.out.println();

        for (String dir : directories) {
            System.out.println("Cleaning: " + dir);
            cleanDirectoryContents(dir);
            System.out.println();
        }

        System.out.println("Summary");
        System.out.println("-------");
        System.out.println("Files deleted:       " + deletedFiles);
        System.out.println("Directories removed: " + deletedDirs);
        System.out.println("Failed (locked/in use): " + skippedLocked);
        System.out.println("Failed (other):      " + failedDeletes);

        if (skippedLocked > 0 || failedDeletes > 0) {
            System.out.println();
            System.out.println("Note: Some items could not be removed because they are locked by");
            System.out.println("running programs, or because this process lacks permission.");
            System.out.println("Close apps that may be using temp files and re-run as Administrator");
            System.out.println("for Prefetch and C:\\Windows\\Temp.");
        }
    }

    /**
     * Build a de-duplicated set of temp locations.
     * On Windows, TEMP, TMP, and java.io.tmpdir often resolve to the same folder,
     * so the original code cleaned the user temp three times and skipped Windows\\Temp.
     */
    private static Set<String> collectUniqueTempDirectories() {
        Set<String> unique = new LinkedHashSet<String>();
        List<String> candidates = new ArrayList<String>();

        // User temp (java property)
        addIfPresent(candidates, System.getProperty("java.io.tmpdir"));

        // User TEMP / TMP env vars (often identical to each other and to java.io.tmpdir)
        addIfPresent(candidates, System.getenv("TEMP"));
        addIfPresent(candidates, System.getenv("TMP"));

        // LocalAppData\\Temp (explicit user temp)
        String localAppData = System.getenv("LOCALAPPDATA");
        if (localAppData != null && !localAppData.trim().isEmpty()) {
            addIfPresent(candidates, localAppData + File.separator + "Temp");
        }

        // System-wide Windows temp (frequently missed when TEMP/TMP point at user temp)
        String systemRoot = System.getenv("SystemRoot");
        if (systemRoot == null || systemRoot.trim().isEmpty()) {
            systemRoot = System.getenv("WINDIR");
        }
        if (systemRoot != null && !systemRoot.trim().isEmpty()) {
            addIfPresent(candidates, systemRoot + File.separator + "Temp");
            addIfPresent(candidates, systemRoot + File.separator + "Prefetch");
        }

        // Normalize to absolute canonical paths so duplicates collapse reliably
        for (String path : candidates) {
            try {
                File f = new File(path);
                if (f.exists() && f.isDirectory()) {
                    unique.add(f.getCanonicalPath());
                } else {
                    System.out.println("Skipping missing directory: " + path);
                }
            } catch (IOException e) {
                // Fall back to absolute path if canonicalization fails
                File f = new File(path);
                if (f.exists() && f.isDirectory()) {
                    unique.add(f.getAbsolutePath());
                }
            }
        }

        return unique;
    }

    private static void addIfPresent(List<String> list, String path) {
        if (path != null && !path.trim().isEmpty()) {
            // Strip trailing separators for consistent comparison later
            String trimmed = path.trim();
            while (trimmed.endsWith("\\") || trimmed.endsWith("/")) {
                trimmed = trimmed.substring(0, trimmed.length() - 1);
            }
            list.add(trimmed);
        }
    }

    /**
     * Delete contents of a directory (not the root directory itself).
     * Uses a bottom-up file tree walk so nested files are removed before parents.
     */
    private static void cleanDirectoryContents(String directoryPath) {
        final Path root = Paths.get(directoryPath);
        if (!Files.isDirectory(root)) {
            System.out.println("  Directory does not exist or is not a directory: " + directoryPath);
            return;
        }

        try {
            Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    // Never delete the root path as a file (safety)
                    if (file.equals(root)) {
                        return FileVisitResult.CONTINUE;
                    }
                    deletePath(file, false);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) {
                    System.out.println("  Access denied / failed to visit: " + file + " (" + safeMessage(exc) + ")");
                    failedDeletes++;
                    // Continue cleaning other files
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path dir, IOException exc) {
                    if (exc != null) {
                        System.out.println("  Error after visiting directory: " + dir + " (" + safeMessage(exc) + ")");
                        failedDeletes++;
                        return FileVisitResult.CONTINUE;
                    }
                    // Keep the root temp folder; only remove subdirectories
                    if (dir.equals(root)) {
                        return FileVisitResult.CONTINUE;
                    }
                    deletePath(dir, true);
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            System.out.println("  Failed to walk directory: " + directoryPath + " (" + safeMessage(e) + ")");
            failedDeletes++;
        }
    }

    /**
     * Attempt to delete a file or directory after clearing read-only / system attributes
     * that commonly block File.delete() and Files.delete() on Windows.
     */
    private static void deletePath(Path path, boolean isDirectory) {
        try {
            clearWindowsReadOnly(path);

            Files.delete(path);
            if (isDirectory) {
                deletedDirs++;
                System.out.println("  Deleted directory: " + path);
            } else {
                deletedFiles++;
                System.out.println("  Deleted: " + path);
            }
        } catch (java.nio.file.AccessDeniedException e) {
            skippedLocked++;
            System.out.println("  Access denied: " + path);
        } catch (java.nio.file.FileSystemException e) {
            // Typically "The process cannot access the file because it is being used by another process"
            skippedLocked++;
            System.out.println("  In use / locked: " + path + " (" + safeMessage(e) + ")");
        } catch (IOException e) {
            failedDeletes++;
            System.out.println("  Failed to delete: " + path + " (" + safeMessage(e) + ")");
        }
    }

    /**
     * Clear DOS read-only (and related) flags so delete can succeed.
     * The original code never cleared these, so many temp files failed silently.
     */
    private static void clearWindowsReadOnly(Path path) {
        try {
            DosFileAttributeView dos = Files.getFileAttributeView(path, DosFileAttributeView.class);
            if (dos != null) {
                dos.setReadOnly(false);
                // System/hidden flags can also block deletion in some edge cases
                try {
                    dos.setSystem(false);
                } catch (IOException ignored) {
                    // Not always permitted; ignore
                }
            }
        } catch (IOException ignored) {
            // Non-Windows or unsupported ? fall through and try delete anyway
        } catch (UnsupportedOperationException ignored) {
            // Same as above
        }

        // Fallback for APIs that still respect java.io write flag
        File asFile = path.toFile();
        if (!asFile.canWrite()) {
            asFile.setWritable(true);
        }
    }

    private static String safeMessage(Throwable t) {
        String msg = t.getMessage();
        return msg != null ? msg : t.getClass().getSimpleName();
    }
}
