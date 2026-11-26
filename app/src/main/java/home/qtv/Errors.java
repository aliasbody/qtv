package home.qtv;

import android.content.Context;

/**
 * Turns an exception into a short sentence for the user, in the device's language (strings.xml). The network code
 * (Xtream, Catalog) throws typed exceptions and never builds messages itself, so every wording lives here.
 */
final class Errors {
    private Errors() {}

    static String text(Context ctx, Throwable e) {
        // Catalog wraps a failed parallel download; the cause is the real error.
        if (e instanceof java.util.concurrent.ExecutionException && e.getCause() != null) e = e.getCause();

        if (e instanceof java.net.UnknownHostException) return ctx.getString(R.string.err_unknown_host);
        if (e instanceof java.net.SocketTimeoutException) return ctx.getString(R.string.err_timeout);
        if (e instanceof java.net.ConnectException) return ctx.getString(R.string.err_connect);
        if (e instanceof Xtream.HttpStatus) return ctx.getString(R.string.err_http, ((Xtream.HttpStatus) e).code);
        if (e instanceof Xtream.NotJson) return ctx.getString(R.string.err_not_json);
        if (e instanceof Xtream.LoginRefused) return ctx.getString(R.string.err_login);
        if (e instanceof Xtream.NoAgentAccepted) return ctx.getString(R.string.err_agents, ((Xtream.NoAgentAccepted) e).tried);

        // Anything else (a socket reset, a full disk…): the system's own message, else the error's name.
        String m = e.getMessage();
        return m == null ? e.getClass().getSimpleName() : m;
    }
}
