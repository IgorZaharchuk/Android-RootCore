package com.rootcore.smoketest;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;

public final class SmokeProvider extends ContentProvider {
    private static final String[] COLUMNS = {
            "_id", "name", "score", "payload"
    };

    private static final byte[] FIRST_BLOB = {
            0, 1, 2, 17, 64, 127, (byte) 0xFF
    };

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor query(
            Uri uri,
            String[] projection,
            String selection,
            String[] selectionArgs,
            String sortOrder
    ) {
        String[] columns = projection == null ? COLUMNS : projection;
        MatrixCursor cursor = new MatrixCursor(columns);

        Object[] first = new Object[columns.length];
        Object[] second = new Object[columns.length];

        for (int i = 0; i < columns.length; i++) {
            switch (columns[i]) {
                case "_id":
                    first[i] = 101L;
                    second[i] = 202L;
                    break;
                case "name":
                    first[i] = "first-row";
                    second[i] = "second-row";
                    break;
                case "score":
                    first[i] = 37L;
                    second[i] = 82L;
                    break;
                case "payload":
                    first[i] = FIRST_BLOB.clone();
                    second[i] = new byte[] { 9, 8, 7 };
                    break;
                default:
                    throw new IllegalArgumentException(
                            "Unknown fixture column: " + columns[i]);
            }
        }

        cursor.addRow(first);
        cursor.addRow(second);
        return cursor;
    }

    @Override
    public String getType(Uri uri) {
        return "vnd.android.cursor.dir/vnd.rootcore.smoketest";
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("Read-only fixture");
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("Read-only fixture");
    }

    @Override
    public int update(
            Uri uri, ContentValues values,
            String selection, String[] selectionArgs
    ) {
        throw new UnsupportedOperationException("Read-only fixture");
    }
}
