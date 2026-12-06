package app.mybooks.fixtures;

import android.database.Cursor;
import android.database.MatrixCursor;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.DocumentsProvider;
import java.io.File;
import java.io.FileNotFoundException;

/** Separate test APK owns only disposable documents; no target-app runtime dependency. */
public final class DeleteFixtureDocumentsProvider extends DocumentsProvider {
    public boolean onCreate() { return true; }
    private File document(String id) {
        if (!id.matches("fixture-[a-z0-9-]+\\.wav")) throw new IllegalArgumentException("Not a fixture document");
        return new File(getContext().getFilesDir(), id);
    }
    public Cursor queryRoots(String[] projection) { return new MatrixCursor(projection != null ? projection : new String[]{DocumentsContract.Root.COLUMN_ROOT_ID}); }
    public Cursor queryChildDocuments(String parent, String[] projection, String sort) { return new MatrixCursor(projection != null ? projection : new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID}); }
    public Cursor queryDocument(String id, String[] projection) {
        String[] columns = projection != null ? projection : new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_FLAGS, DocumentsContract.Document.COLUMN_SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED};
        MatrixCursor cursor = new MatrixCursor(columns);
        File file = document(id);
        if (!file.exists()) return cursor;
        Object[] values = new Object[columns.length];
        for (int i = 0; i < columns.length; i++) {
            switch (columns[i]) {
                case DocumentsContract.Document.COLUMN_DOCUMENT_ID: values[i] = id; break;
                case DocumentsContract.Document.COLUMN_DISPLAY_NAME: values[i] = file.getName(); break;
                case DocumentsContract.Document.COLUMN_MIME_TYPE: values[i] = "audio/wav"; break;
                case DocumentsContract.Document.COLUMN_FLAGS: values[i] = DocumentsContract.Document.FLAG_SUPPORTS_DELETE | DocumentsContract.Document.FLAG_SUPPORTS_WRITE; break;
                case DocumentsContract.Document.COLUMN_SIZE: values[i] = file.length(); break;
                case DocumentsContract.Document.COLUMN_LAST_MODIFIED: values[i] = file.lastModified(); break;
            }
        }
        cursor.addRow(values); return cursor;
    }
    public ParcelFileDescriptor openDocument(String id, String mode, CancellationSignal signal) throws FileNotFoundException { return ParcelFileDescriptor.open(document(id), ParcelFileDescriptor.parseMode(mode)); }
    public void deleteDocument(String id) { if (!document(id).delete()) throw new IllegalStateException("Fixture deletion failed"); }
}
