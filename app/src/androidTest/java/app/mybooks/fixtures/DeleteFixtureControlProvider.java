package app.mybooks.fixtures;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

/** Test-only control can address only fixed QA packages and disposable fixture names. */
public final class DeleteFixtureControlProvider extends ContentProvider {
    public boolean onCreate() { return true; }
    public Bundle call(String method, String id, Bundle extras) {
        String targetPackage;
        switch (getContext().getPackageName()) {
            case "app.mybooks.dialqa.test": targetPackage = "app.mybooks.dialqa"; break;
            case "app.mybooks.redesignqa.test": targetPackage = "app.mybooks.redesignqa"; break;
            default: throw new IllegalArgumentException("Not an isolated fixture");
        }
        if (id == null || !id.matches("fixture-[a-z0-9-]+\\.wav")) throw new IllegalArgumentException("Not an isolated fixture");
        File file = new File(getContext().getFilesDir(), id);
        Uri uri = DocumentsContract.buildDocumentUri(getContext().getPackageName() + ".deletefiles", id);
        switch (method) {
            case "create":
                try (FileOutputStream output = new FileOutputStream(file)) { output.write(new byte[128]); }
                catch (IOException error) { throw new IllegalStateException(error); }
                getContext().grantUriPermission(targetPackage, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION); break;
            case "write": getContext().grantUriPermission(targetPackage, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION); break;
            case "cleanup": getContext().revokeUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION); file.delete(); break;
            case "exists": break;
            default: throw new IllegalArgumentException("Unsupported fixture operation");
        }
        Bundle result = new Bundle(); result.putString("uri", uri.toString()); result.putBoolean("exists", file.exists()); return result;
    }
    public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sort) { return null; }
    public String getType(Uri uri) { return null; }
    public Uri insert(Uri uri, ContentValues values) { return null; }
    public int delete(Uri uri, String selection, String[] args) { return 0; }
    public int update(Uri uri, ContentValues values, String selection, String[] args) { return 0; }
}
