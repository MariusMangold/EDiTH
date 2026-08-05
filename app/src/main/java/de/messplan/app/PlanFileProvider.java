package de.messplan.app;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;

public class PlanFileProvider extends ContentProvider {
    private static final String SHARED_DIRECTORY = "shared_plans";

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public String getType(Uri uri) {
        return ScheduleFileCodec.MIME_TYPE;
    }

    @Override
    public Cursor query(
            Uri uri,
            String[] projection,
            String selection,
            String[] selectionArgs,
            String sortOrder
    ) {
        File file;
        try {
            file = resolveFile(uri);
        } catch (FileNotFoundException exception) {
            return null;
        }
        String[] columns = projection == null
                ? new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}
                : projection;
        MatrixCursor cursor = new MatrixCursor(columns, 1);
        MatrixCursor.RowBuilder row = cursor.newRow();
        for (String column : columns) {
            if (OpenableColumns.DISPLAY_NAME.equals(column)) {
                row.add(file.getName());
            } else if (OpenableColumns.SIZE.equals(column)) {
                row.add(file.length());
            } else {
                row.add(null);
            }
        }
        return cursor;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode)
            throws FileNotFoundException {
        if (!"r".equals(mode)) {
            throw new FileNotFoundException("EDiTH share files are read-only");
        }
        return ParcelFileDescriptor.open(
                resolveFile(uri),
                ParcelFileDescriptor.MODE_READ_ONLY
        );
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("Insert is not supported");
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("Delete is not supported");
    }

    @Override
    public int update(
            Uri uri,
            ContentValues values,
            String selection,
            String[] selectionArgs
    ) {
        throw new UnsupportedOperationException("Update is not supported");
    }

    private File resolveFile(Uri uri) throws FileNotFoundException {
        if (getContext() == null) {
            throw new FileNotFoundException("Provider is not ready");
        }
        String fileName = uri.getLastPathSegment();
        if (fileName == null
                || !fileName.endsWith(ScheduleFileCodec.FILE_EXTENSION)
                || !fileName.matches("[A-Za-z0-9._-]+")) {
            throw new FileNotFoundException("Invalid EDiTH file name");
        }

        File root = new File(getContext().getCacheDir(), SHARED_DIRECTORY);
        File file = new File(root, fileName);
        try {
            String rootPath = root.getCanonicalPath() + File.separator;
            if (!file.getCanonicalPath().startsWith(rootPath) || !file.isFile()) {
                throw new FileNotFoundException("EDiTH file does not exist");
            }
        } catch (IOException exception) {
            FileNotFoundException failure =
                    new FileNotFoundException("Cannot resolve EDiTH file");
            failure.initCause(exception);
            throw failure;
        }
        return file;
    }
}
