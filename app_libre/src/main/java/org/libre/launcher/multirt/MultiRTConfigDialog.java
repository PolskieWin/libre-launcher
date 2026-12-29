package org.libre.launcher.multirt;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;

import androidx.activity.result.ActivityResultLauncher;
import androidx.recyclerview.widget.RecyclerView;

import org.libre.launcher.R;
import org.libre.launcher.Tools;
import org.libre.launcher.dialogs.PackageSelector;
import org.libre.launcher.dialogs.PackageAdapter;

import java.lang.ref.WeakReference;

public class MultiRTConfigDialog extends PackageSelector {
    private static WeakReference<MultiRTConfigDialog> sActiveDialog;

    private static Activity findActivity(Context context) {
        while (context instanceof ContextWrapper) {
            if (context instanceof Activity) return (Activity) context;
            context = ((ContextWrapper) context).getBaseContext();
        }
        return null;
    }

    public static void refreshActive() {
        MultiRTConfigDialog dialog = sActiveDialog != null ? sActiveDialog.get() : null;
        if (dialog != null) {
            Tools.runOnUiThread(dialog::refresh);
        }
    }

    public void show(){
        sActiveDialog = new WeakReference<>(this);
        refresh();
        mDialog.show();
    }
    @SuppressLint("NotifyDataSetChanged") //only used to completely refresh the list, it is necessary
    public void refresh() {
        RecyclerView.Adapter<?> adapter = mDialogView.getAdapter();
        if(adapter != null) adapter.notifyDataSetChanged();
    }
    protected int getTitleRes() { return R.string.multirt_config_title; }
    protected int getPositiveButtonText() { return R.string.multirt_config_add; }
    protected int getNeutralButtonText() { return R.string.multirt_delete_runtime; }
    protected int getEditingButtonLabel() { return R.string.multirt_config_setdefault; }
    protected PackageAdapter<?> createAdapter(Context context, PackageSelector dialog) {
        RTRecyclerViewAdapter adapter = new RTRecyclerViewAdapter(dialog);
        // Needed to install the downloadable runtimes from the bundled assets
        Activity activity = findActivity(context);
        if (activity != null) adapter.setActivity(activity);
        return adapter;
    }
    protected void onPositive(Context context, ActivityResultLauncher<Object> launcher) { launcher.launch(null); }
}
