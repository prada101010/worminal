package com.worminal.app.util;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.widget.Toast;

import com.worminal.app.R;
import com.worminal.app.file.WorminalDocumentsProvider;

public final class HomeAccess {

    private HomeAccess() {}

    public static String authority(Context context) {
        return context.getPackageName() + ".documents";
    }

    public static Uri homeRootUri(Context context) {
        return DocumentsContract.buildRootUri(authority(context), WorminalDocumentsProvider.ROOT_HOME);
    }

    public static Uri distroRootUri(Context context, String distroId) {
        return DocumentsContract.buildRootUri(authority(context),
            WorminalDocumentsProvider.PREFIX_DISTRO + distroId);
    }

    public static void openHome(Activity activity) {
        Intent open = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        open.addCategory(Intent.CATEGORY_OPENABLE);
        open.setType("*/*");
        open.putExtra(DocumentsContract.EXTRA_INITIAL_URI, homeRootUri(activity));
        open.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        try {
            activity.startActivity(open);
            return;
        } catch (ActivityNotFoundException ignored) {
        } catch (Throwable ignored) {
        }
        /* Some file managers accept only ACTION_VIEW for a root document. */
        try {
            Intent view = new Intent(Intent.ACTION_VIEW);
            view.setDataAndType(homeRootUri(activity), "vnd.android.document/root");
            view.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            activity.startActivity(Intent.createChooser(view, activity.getString(R.string.open_home)));
            return;
        } catch (Throwable ignored) {
        }
        Toast.makeText(activity, R.string.home_unavailable, Toast.LENGTH_LONG).show();
    }

    public static void openFolderPicker(Activity activity, int requestCode) {
        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        pick.putExtra(DocumentsContract.EXTRA_INITIAL_URI, homeRootUri(activity));
        pick.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try {
            activity.startActivityForResult(pick, requestCode);
        } catch (Throwable t) {
            Toast.makeText(activity, R.string.home_unavailable, Toast.LENGTH_LONG).show();
        }
    }
}
