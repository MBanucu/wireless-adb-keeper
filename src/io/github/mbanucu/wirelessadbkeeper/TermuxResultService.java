package io.github.mbanucu.wirelessadbkeeper;

import android.app.Service;
import android.content.Intent;
import android.os.Bundle;
import android.os.IBinder;
import android.os.SystemClock;
import android.util.Log;

import io.github.mbanucu.termux.TermuxContract;
import io.github.mbanucu.termux.TermuxResult;

/**
 * Receives what Termux sends back for a {@code RUN_COMMAND} the app started.
 *
 * <p>Termux &ge; 0.109 sends the result to the {@code PendingIntent} in the
 * {@code com.termux.RUN_COMMAND_PENDING_INTENT} extra. The base intent names
 * this service and carries the script path; Termux adds a {@code result}
 * {@link Bundle} with {@code stdout}, {@code stderr}, {@code exitCode},
 * {@code err} and {@code errmsg}. The keys and the parser come from
 * {@code io.github.mbanucu:termux-result:0.1.0}; {@code tools/ResultProbe.java}
 * pins the parser's half.
 *
 * <p>This is deliberately a service, not a receiver: it is the shape Termux's
 * RUN_COMMAND example uses, and the PendingIntent is created by this app, so
 * the service does not need to be exported.
 */
public final class TermuxResultService extends Service {
    static final String EXTRA_SCRIPT = "io.github.mbanucu.wirelessadbkeeper.SCRIPT";

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            record(intent);
        } catch (Throwable t) {
            // A result delivery must never take the process down.
            Log.w(Ensurer.TAG, "Termux result could not be read: " + t);
        } finally {
            stopSelf(startId);
        }
        return START_NOT_STICKY;
    }

    private void record(Intent intent) {
        if (intent == null) return;
        String script = intent.getStringExtra(EXTRA_SCRIPT);
        Bundle bundle = intent.getBundleExtra(TermuxContract.RESULT_BUNDLE);
        if (bundle == null) {
            Diag.warn(this, "script.no_result",
                    "script=" + basename(script) + " Termux sent no result bundle");
            return;
        }

        Integer exitCode = bundle.containsKey(TermuxContract.RESULT_EXIT_CODE)
                ? bundle.getInt(TermuxContract.RESULT_EXIT_CODE) : null;
        TermuxResult result = TermuxResult.parse(
                script,
                bundle.getString(TermuxContract.RESULT_STDOUT, ""),
                bundle.getString(TermuxContract.RESULT_STDERR, ""),
                exitCode,
                bundle.getInt(TermuxContract.RESULT_ERR, TermuxResult.ERR_OK),
                bundle.getString(TermuxContract.RESULT_ERRMSG, ""),
                SystemClock.elapsedRealtime());

        String code = result.isScript(PinnedPort.SCRIPT_NAME)
                ? "pin.result" : "script.result";
        if (result.isScript(PinnedPort.SCRIPT_NAME)) {
            // PinnedPort owns the pin reason codes: one event, with the specific
            // cause (allow-external-apps, refused, non-zero, ...).
            PinnedPort.recordResult(this, result);
            return;
        }
        if (result.ok()) {
            Diag.info(this, code, result.journal());
        } else {
            Diag.warn(this, code, result.journal());
        }
        if (result.isScript(WifiRadio.SCRIPT_NAME)) {
            WifiRadio.recordResult(result);
        }
    }

    private static String basename(String path) {
        if (path == null) return "";
        int slash = path.lastIndexOf('/');
        return slash < 0 ? path : path.substring(slash + 1);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
