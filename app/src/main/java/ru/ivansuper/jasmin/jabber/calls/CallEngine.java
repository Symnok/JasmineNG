package ru.ivansuper.jasmin.jabber.calls;

/** b160: what runs a call: a Jabber session's calls ({@link Calls}) or an ICQ session's ({@link IcqCalls}). */
interface CallEngine {
    void post(Runnable r);

    void doAccept(Calls.Call c);

    void doDecline(Calls.Call c, String reason);

    void doHangup(Calls.Call c);

    void doMute(Calls.Call c, boolean muted);
}
