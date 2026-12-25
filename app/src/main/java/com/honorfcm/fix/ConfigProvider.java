package com.honorfcm.fix;

import android.content.ContentProvider;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.text.TextUtils;

import java.util.Set;

/**
 * 只读配置提供者：system_server 直接来拉，不依赖广播发送方身份
 * （实测 system_server 里收到的 APP 广播 sender uid 会被记成 1000 / pkg=null，没法用来鉴权）。
 *
 * <p>authority 由本 App 独占，内容就是用户勾的列表，不敏感；不实现写操作。
 */
public final class ConfigProvider extends ContentProvider {

    public static final String AUTHORITY = "com.honorfcm.fix.config";
    public static final Uri URI = Uri.parse("content://" + AUTHORITY + "/config");
    public static final String COL_ALLOW = "allow";
    public static final String COL_AUTO = "auto";
    public static final String COL_FLAGS = "flags";

    @Override
    public boolean onCreate() {
        // 1.0.3 → 1.0.4 的迁移在 provider 进程里先做，保证 system_server 拉到的就是修正后的开关
        if (getContext() != null) {
            AppConfig.migrate(getContext());
        }
        return true;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        MatrixCursor c = new MatrixCursor(new String[]{COL_ALLOW, COL_AUTO, COL_FLAGS}, 1);
        if (getContext() == null) {
            return c;
        }
        Set<String> allow = AppConfig.allow(getContext());
        c.addRow(new Object[]{
                TextUtils.join(",", allow),
                AppConfig.auto(getContext()) ? 1 : 0,
                AppConfig.flags(getContext()),
        });
        return c;
    }

    @Override
    public String getType(Uri uri) {
        return ContentResolver.CURSOR_ITEM_BASE_TYPE + "/vnd.honorfcm.config";
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("read-only");
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("read-only");
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("read-only");
    }
}
