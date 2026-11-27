/*
 *  Copyright (c) 2025-2026 twinlife SA.
 *  SPDX-License-Identifier: AGPL-3.0-only
 *
 *  Contributors:
 *   Romain Kolb (romain.kolb@skyrock.com)
 */

package org.twinlife.twinme.utils;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Parcelable;
import android.text.SpannableStringBuilder;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.twinlife.twinlife.Twinlife;
import org.twinlife.twinme.ui.Intents;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public class ShareUtils {
    private static final String LOG_TAG = "ShareUtils";
    private static final boolean DEBUG = false;

    private static final String FILE_PROVIDER_SUFFIX = ".fileprovider";

    /**
     * Filter to accept a content:// URI served by one of our own providers when it designates a file
     * that the user has explicitly exported (the provider is defined by the application).
     */
    public interface ExportedSource {

        boolean isExported(@NonNull Uri uri);
    }

    @Nullable
    public static CharSequence getSharedText(@NonNull Intent intent) {

        if (!intent.hasExtra(Intent.EXTRA_TEXT)) {
            return null;
        }

        if (Intent.ACTION_SEND_MULTIPLE.equals(intent.getAction())) {
            // Multiple items shared -> EXTRA_TEXT may be an array of lines.
            CharSequence[] lines = intent.getCharSequenceArrayExtra(Intent.EXTRA_TEXT);
            if (lines != null) {
                SpannableStringBuilder stringBuilder = new SpannableStringBuilder();
                for (int i = 0; i < lines.length; i++) {
                    CharSequence line = lines[i];
                    stringBuilder.append(line);
                    if (i < lines.length - 1) {
                        stringBuilder.append("\n");
                    }
                }
                return stringBuilder;
            }
        }

        return intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
    }

    @NonNull
    public static List<FileInfo> getSharedFiles(@NonNull Context context, @NonNull Intent intent) {

        return getSharedFiles(context, intent, null);
    }

    /**
     * Get the files shared by the intent.  The URIs that designate one of our private files are rejected
     * unless the optional exported source filter recognizes a file that was exported by the user.
     *
     * @param context the context.
     * @param intent the intent received from another application.
     * @param exportedSource the optional filter to accept the files that we have exported.
     * @return the list of files that can be shared.
     */
    @NonNull
    public static List<FileInfo> getSharedFiles(@NonNull Context context, @NonNull Intent intent,
                                                @Nullable ExportedSource exportedSource) {

        // Look for files shared by other apps
        List<FileInfo> fileInfos = new ArrayList<>();
        if (intent.getClipData() != null && intent.getClipData().getItemCount() > 0) {
            for (int i = 0; i < intent.getClipData().getItemCount(); i++) {
                Uri uri = intent.getClipData().getItemAt(i).getUri();
                if (isAcceptableSource(context, uri, exportedSource)) {
                    fileInfos.add(new FileInfo(context, uri));
                }
            }
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(intent.getAction()) && intent.hasExtra(Intent.EXTRA_STREAM)) {
            ArrayList<Parcelable> streams = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (streams != null) {
                for (Parcelable parcelable : streams) {
                    if (parcelable instanceof Uri && isAcceptableSource(context, (Uri) parcelable, exportedSource)) {
                        fileInfos.add(new FileInfo(context, (Uri) parcelable));
                    }
                }
            }
        } else if (Intent.ACTION_SEND.equals(intent.getAction()) && intent.hasExtra(Intent.EXTRA_STREAM)) {
            Parcelable stream = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (stream instanceof Uri && isAcceptableSource(context, (Uri) stream, exportedSource)) {
                fileInfos.add(new FileInfo(context, (Uri) stream));
            }
        }

        return fileInfos;
    }

    /**
     * Check that an URI shared by another application can be read safely.  The share entry point is an
     * exported activity, so any application can send us an URI.  A file:// URI can point inside our own
     * private storage (databases, shared_prefs) and a content:// URI served by one of our own providers
     * gives access to our private files: in both cases we would read the file with our own permissions
     * and send it.  Accept only content:// URIs that are not served by one of our own providers.
     *
     * @param context the context used to get our package name.
     * @param uri the URI shared by the other application.
     * @return true if the URI can be read and shared.
     */
    public static boolean isAcceptableSource(@NonNull Context context, @Nullable Uri uri) {

        if (uri == null || !"content".equals(uri.getScheme())) {
            return false;
        }

        String authority = uri.getAuthority();
        if (authority == null) {
            return false;
        }

        // The ContentResolver removes the user id prefix ("0@authority") before looking for the provider:
        // do the same otherwise "0@<applicationId>.fileprovider" is accepted and resolves to our provider.
        final int userIdEnd = authority.lastIndexOf('@');
        if (userIdEnd >= 0) {
            authority = authority.substring(userIdEnd + 1);
        }
        if (authority.isEmpty()) {
            return false;
        }

        // Reject our own content providers (for example <applicationId>.fileprovider).
        final String packageName = context.getPackageName();
        return !authority.equals(packageName) && !authority.startsWith(packageName + ".");
    }

    /**
     * Create the chooser to share our content with another application.
     * <p>
     * Currently it creates a chooser with the default settings.
     *
     * @param context the context used to find our own share activities. Unused for now.
     * @param intent the ACTION_SEND or ACTION_SEND_MULTIPLE intent.
     * @param title the chooser title.
     * @return the chooser intent.
     */
    @NonNull
    public static Intent createShareChooser(@SuppressWarnings("unused") @NonNull Context context, @NonNull Intent intent, @Nullable CharSequence title) {

        return Intent.createChooser(intent, title);
    }

    /**
     * Check whether the URI designates a conversation file served by our own file provider, that is an
     * URI of the form <code>content://&lt;applicationId&gt;.fileprovider/conversations/&lt;uuid&gt;/&lt;file&gt;</code>.
     * Such URI is produced when the user exports an image, a video or an audio file of a conversation
     * and it comes back to us when the user selects our application to share it.
     * <p>
     * The URI can be forged by another application: the file is accepted only when it exists and
     * when its real path is directly within the <code>files/conversations/&lt;uuid&gt;</code> directory.
     *
     * @param context the context used to get our package name and our files directory.
     * @param uri the URI to check.
     * @return true if the URI designates an existing conversation file.
     */
    public static boolean isConversationFile(@NonNull Context context, @Nullable Uri uri) {
        if (DEBUG) {
            Log.d(LOG_TAG, "isConversationFile uri=" + uri);
        }

        if (uri == null || !"content".equals(uri.getScheme())) {
            return false;
        }

        if (!(context.getPackageName() + FILE_PROVIDER_SUFFIX).equals(uri.getAuthority())) {
            return false;
        }

        // The path segments are decoded: a segment can contain a '/' when it was encoded as %2F.
        final List<String> segments = uri.getPathSegments();
        if (segments.size() != 3 || !Twinlife.CONVERSATIONS_DIR.equals(segments.get(0))) {
            return false;
        }

        final String conversationDir = segments.get(1);
        final String name = segments.get(2);
        try {
            // UUID.fromString() accepts some non canonical forms: compare with the canonical form.
            if (!UUID.fromString(conversationDir).toString().equals(conversationDir)) {
                return false;
            }
        } catch (IllegalArgumentException exception) {
            return false;
        }
        if (name.isEmpty() || name.indexOf(File.separatorChar) >= 0 || name.equals(".") || name.equals("..")) {
            return false;
        }

        // Resolve the symbolic links and verify that we are still in the conversation directory.
        final File directory = new File(new File(context.getFilesDir(), Twinlife.CONVERSATIONS_DIR), conversationDir);
        final File file = new File(directory, name);
        try {
            final File canonicalFile = file.getCanonicalFile();

            return canonicalFile.isFile() && directory.getCanonicalFile().equals(canonicalFile.getParentFile());

        } catch (IOException exception) {
            // Cannot resolve the real path: reject to be safe.
            return false;
        }
    }

    //
    // Private methods
    //

    private static boolean isAcceptableSource(@NonNull Context context, @Nullable Uri uri,
                                              @Nullable ExportedSource exportedSource) {

        if (uri == null) {
            return false;
        }

        // A file that the user has exported is served by our own provider and is rejected below.
        if (exportedSource != null && exportedSource.isExported(uri)) {
            return true;
        }

        return isAcceptableSource(context, uri);
    }
}
