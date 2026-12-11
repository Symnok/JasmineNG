package ru.ivansuper.jasmin.Service;

import android.app.PendingIntent;

/**
 * Represents a handler for a PendingIntent.
 * <p>
 * This abstract class provides a base for handling PendingIntents.
 * Subclasses should implement the {@link #run()} method to define the action
 * to be performed when the PendingIntent is triggered.
 * </p>
 * <p>
 * Each handler is assigned a unique ID, which can be used to identify it.
 * The ID is generated using {@link System#currentTimeMillis()} by default,
 * but can also be specified in the constructor.
 * </p>
 */
public abstract class PendingIntentHandler {
    private static int lastCode = jasminSvc.REQUEST_CODE_PING;
    private static long lastId;

    public long id;
    public PendingIntent intent;
    /** The alarm it uses: one of its own, as tasks sharing one would cancel each other. */
    public final int requestCode;

    public abstract void run();

    public PendingIntentHandler() {
        synchronized (PendingIntentHandler.class) {
            lastId = Math.max(System.currentTimeMillis(), lastId + 1); // two made at once must not get the same one
            this.id = lastId;
            this.requestCode = ++lastCode;
        }
    }

    public PendingIntentHandler(long id) {
        this();
        this.id = id;
    }
}
