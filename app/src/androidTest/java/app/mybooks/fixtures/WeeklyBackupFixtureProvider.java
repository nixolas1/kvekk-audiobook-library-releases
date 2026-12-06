package app.mybooks.fixtures;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Intent;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;

/** Separate test APK owns one disposable document, without target-app runtime dependencies. */
public final class WeeklyBackupFixtureProvider extends ContentProvider {
    public boolean onCreate() { return true; }
    private File file() { return new File(getContext().getFilesDir(), "weekly-backup-fixture.json"); }
    public Bundle call(String method, String arg, Bundle extras) {
        if (!getContext().getPackageName().equals("app.mybooks.coverqa.test")) throw new IllegalArgumentException("Not isolated QA");
        Uri uri = Uri.parse("content://app.mybooks.coverqa.test.weeklybackup/document/weekly-backup-fixture.json");
        try {
            switch (method) {
                case "create":
                    try (FileOutputStream output = new FileOutputStream(file())) { output.write(new byte[0]); }
                    getContext().getSharedPreferences("weekly-fixture", 0).edit().putBoolean("fail", false).commit();
                    getContext().grantUriPermission("app.mybooks.coverqa", uri, Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
                    break;
                case "fail": getContext().getSharedPreferences("weekly-fixture", 0).edit().putBoolean("fail", true).commit(); break;
                case "recover": getContext().getSharedPreferences("weekly-fixture", 0).edit().putBoolean("fail", false).commit(); break;
                case "cleanup":
                    getContext().revokeUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                    file().delete(); break;
                case "read": break;
                default: throw new IllegalArgumentException("Unknown operation");
            }
            Bundle result = new Bundle(); result.putString("uri", uri.toString());
            result.putByteArray("bytes", file().exists() ? Files.readAllBytes(file().toPath()) : new byte[0]); return result;
        } catch (IOException error) { throw new IllegalStateException(error); }
    }
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws java.io.FileNotFoundException {
        if (!"weekly-backup-fixture.json".equals(uri.getLastPathSegment())) throw new IllegalArgumentException("Not fixture");
        if (getContext().getSharedPreferences("weekly-fixture", 0).getBoolean("fail", false)) throw new java.io.FileNotFoundException("Fixture provider unavailable");
        return ParcelFileDescriptor.open(file(), ParcelFileDescriptor.parseMode(mode));
    }
    public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sort) {
        String[] columns = projection != null ? projection : new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        MatrixCursor result = new MatrixCursor(columns); Object[] row = new Object[columns.length];
        for (int i=0; i<columns.length; i++) row[i] = columns[i].equals(OpenableColumns.DISPLAY_NAME) ? file().getName() : columns[i].equals(OpenableColumns.SIZE) ? file().length() : null;
        result.addRow(row); return result;
    }
    public String getType(Uri uri) { return "application/json"; }
    public Uri insert(Uri uri, ContentValues values) { return null; }
    public int delete(Uri uri, String selection, String[] args) { return 0; }
    public int update(Uri uri, ContentValues values, String selection, String[] args) { return 0; }
}
