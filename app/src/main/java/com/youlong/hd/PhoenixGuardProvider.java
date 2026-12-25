// 守护逻辑
package com.youlong.hd;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;




public class PhoenixGuardProvider extends ContentProvider {

    private static final String TAG = "PhoenixGuardProvider";

    @Override
    public boolean onCreate() {
        Log.i(TAG, "provider created");
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        if ("exec".equals(method)) {
            Context ctx = getContext();
            if (ctx == null) return new Bundle();
            return PhoenixBinderGuard.executeBundle(ctx, extras);
        }
        return new Bundle();
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection,
                                  String[] selectionArgs, String sortOrder) { return null; }
    @Override public String getType(Uri uri) { return null; }
    @Override public Uri insert(Uri uri, ContentValues values) { return null; }
    @Override public int delete(Uri uri, String selection, String[] selectionArgs) { return 0; }
    @Override public int update(Uri uri, ContentValues values, String selection,
                                String[] selectionArgs) { return 0; }
}
