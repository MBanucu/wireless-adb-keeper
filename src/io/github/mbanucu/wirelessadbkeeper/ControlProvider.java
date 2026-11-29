package io.github.mbanucu.wirelessadbkeeper;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;

/**
 * Runs the keeper's actions from adb instead of a finger.
 *
 *   adb shell content call --uri content://io.github.mbanucu.wirelessadbkeeper.control \
 *       --method status
 *   adb shell content call --uri ... --method enable
 *
 * The provider is the path that works when the app was force-stopped or only
 * just installed: the platform drops broadcasts to an app in that state, but a
 * provider is started on demand. It also keeps the caller's uid visible, so the
 * gate is a real check and not a guess. {@link ControlReceiver} is the
 * app-reachable twin for the case the `content` command cannot serve.
 *
 * <p>The reply bundle carries "code" (0 ok, 4xx/5xx error) and "data": one
 * key=value line per field for `status`, `profiles`, `pubkey` and `pair`,
 * one line for everything else.
 *
 * <p>The gate, token, reply grammar and extras parser come from
 * {@code io.github.mbanucu:android-control-surface:0.4.0}. This class is the
 * always-compiled manifest entry; the Gradle-only dispatch is
 * {@code src-control/ControlSurfaceImpl.java}, reached through
 * {@link ControlSurfaceBridge}. The dependency-free bootstrap has no library
 * and therefore answers with an explicit not-built error.
 */
public class ControlProvider extends ContentProvider {
    public static final String AUTHORITY = "io.github.mbanucu.wirelessadbkeeper.control";

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        return ControlSurfaceBridge.call(getContext(), Binder.getCallingUid(), method, arg, extras);
    }

    // Nothing is stored here; these exist because a provider must implement them.
    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
