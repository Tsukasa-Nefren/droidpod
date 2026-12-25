package me.hyunseob.droidpod;

import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.json.JSONObject;

/**
 * What {@code phone_share} hands to an app, as the intent behind Android's own
 * share button. The caller names the app, and either a text or a file that is
 * its own: an upload, a screenshot, or what {@code phone_files} saved for it.
 * It never gives an address, a component or an extra, so nothing else on the
 * phone can be reached this way; {@link ShareTargets} finds the app.
 *
 * <p>Android lets an app pass on what it owns in MediaStore, so a file goes
 * there first, just as {@code phone_files} would save it.
 */
final class AppShare {
    static final Set<String> KEYS = new HashSet<>(Arrays.asList(
            "app", "file_id", "saved_operation_id", "text", "timeout_ms", "return_tree", "settle"));
    /** Far more than any message, and well below what one intent can carry. */
    static final int MAX_TEXT = 100_000;

    /** Puts the file into shared storage, or finds it there, and reports it as phone_files does. */
    private interface Save {
        JSONObject run() throws Exception;
    }

    final String mimeType;
    private final String text;
    private final Save save;

    private AppShare(String mimeType, String text, Save save) {
        this.mimeType = mimeType;
        this.text = text;
        this.save = save;
    }

    /** Reads what to hand over and makes sure that it is there. Saves nothing yet. */
    static AppShare of(Context ctx, PhoneAccessibilityService ax, JSONObject p) throws BridgeException {
        if ((p.has("file_id") ? 1 : 0) + (p.has("saved_operation_id") ? 1 : 0) + (p.has("text") ? 1 : 0) != 1) {
            throw BridgeException.notSent("invalid_args", "Provide one of file_id, saved_operation_id or text.");
        }
        if (p.has("text")) {
            Object text = p.opt("text");
            if (!(text instanceof String) || Selector.blank((String) text)) {
                throw BridgeException.notSent("invalid_args", "text must be a non-blank string.");
            }
            if (((String) text).codePointCount(0, ((String) text).length()) > MAX_TEXT) {
                throw BridgeException.notSent("invalid_args", "text is longer than " + MAX_TEXT + " characters.");
            }
            return new AppShare(FileRules.MIME_TEXT, (String) text, null);
        }

        String caller = p.optString(RpcDispatcher.PARAM_CALLER_ID, "");
        FileTransferStore files = FileTransferStore.shared();
        if (p.has("saved_operation_id")) {
            JSONObject saved = files.savedBy(caller, p.optString("saved_operation_id").trim());
            if (saved == null) {
                throw BridgeException.notSent("file_id_not_found",
                        "This client has no finished phone_files write or copy with that operation_id.")
                        .put("hint", "Use the operation_id of your own write or copy that answered sent, or pass file_id.");
            }
            return new AppShare(saved.optString("mime_type"), null, () -> saved);
        }

        String id = p.opt("file_id") instanceof String ? p.optString("file_id") : "";
        if (!FileRules.isValidFileId(id)) {
            throw BridgeException.notSent("invalid_args", "file_id must be a valid handle.");
        }
        if (id.startsWith(InboxStore.PREFIX)) {
            throw BridgeException.notSent("invalid_args",
                    "An inbox file was shared with you, not by you. Upload a file of your own to share it.");
        }
        FileTransferStore.Entry upload = files.find(caller, id);
        if (upload != null) {
            String destination = FileRules.isMimeAllowedForDestination(upload.mimeType, FileRules.DEST_GALLERY)
                    ? FileRules.DEST_GALLERY : FileRules.DEST_DOWNLOADS;
            return new AppShare(upload.mimeType, null, () -> {
                JSONObject there = files.savedCopy(ctx, caller, id);
                return there != null ? there : files.copy(ctx, caller, id, destination, null);
            });
        }
        // Screenshots follow Sensitive App Guard, as when phone_files copies one.
        if (ax == null || ax.sensitiveOnScreen() != null || ax.images.find(caller, id).entry == null) {
            throw ImageStore.noHandle();
        }
        return new AppShare(FileRules.MIME_JPEG, null, () -> {
            JSONObject there = ax.images.savedCopy(ctx, caller, id);
            return there != null ? there : ax.images.copyTo(ctx, caller, id, FileRules.DEST_GALLERY, null);
        });
    }

    /** The share, still without its app and its file. */
    Intent intent() {
        Intent send = new Intent(Intent.ACTION_SEND).setType(mimeType)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        // A share of the same type would look to Android like the one the app was opened with last,
        // and only bring that back to the front, with the old file or text in it.
        if (Build.VERSION.SDK_INT >= 29) send.setIdentifier(UUID.randomUUID().toString());
        else send.addFlags(Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
        if (text != null) send.putExtra(Intent.EXTRA_TEXT, text);
        return send;
    }

    /** Puts the file into the share, for this one app to read. Returns where it is, or null for a text. */
    JSONObject attachFile(Context ctx, Intent send) throws Exception {
        if (save == null) return null;
        JSONObject saved = save.run();
        String address = saved.optString("uri", "");
        if (address.isEmpty()) {
            throw BridgeException.notSent("save_failed",
                    "The file was saved, but the phone's media library has no entry for it to hand over.");
        }
        Uri uri = Uri.parse(address);
        if (!GallerySave.exists(ctx, saved.optString("destination"), uri)) {
            throw BridgeException.notSent("file_id_not_found",
                    "The saved file was deleted on the phone.")
                    .put("hint", "Write or copy it to the phone again with a new operation_id, then share that.");
        }
        send.putExtra(Intent.EXTRA_STREAM, uri);
        // The permission to read goes with the clip, not with the extra.
        send.setClipData(ClipData.newRawUri(saved.optString("file_name"), uri));
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        return saved;
    }
}
