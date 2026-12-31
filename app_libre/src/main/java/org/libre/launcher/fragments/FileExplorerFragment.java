package org.libre.launcher.fragments;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.text.Editable;
import android.text.TextWatcher;
import android.text.format.Formatter;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import org.libre.launcher.LibreApplication;
import org.libre.launcher.R;
import org.libre.launcher.Tools;
import org.libre.launcher.instances.Instance;
import org.libre.launcher.instances.Instances;
import org.libre.launcher.utils.FileUtils;
import org.libre.launcher.utils.ThemeColors;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

public class FileExplorerFragment extends Fragment {
    public static final String TAG = "FileExplorerFragment";
    public static final String EXTRA_INITIAL_PATH = "initial_path";
    public static final String EXTRA_ROOT_PATH = "root_path";

    private static final long MAX_EDITABLE_BYTES = 512L * 1024L;
    private static final int READONLY_PREVIEW_BYTES = 256 * 1024;

    private static final int SORT_NAME_ASC = 0;
    private static final int SORT_NAME_DESC = 1;
    private static final int SORT_SIZE_DESC = 2;
    private static final int SORT_DATE_DESC = 3;
    private static final int SORT_TYPE = 4;

    private File mCurrentDirectory;
    private File mRootDirectory;

    private RecyclerView mRecyclerView;
    private View mEmptyView;
    private LinearLayout mBreadcrumbContainer;
    private TextView mTitleView;
    private FileAdapter mAdapter;

    private LinearLayout mSearchBar;
    private EditText mSearchInput;
    private LinearLayout mClipboardBar;
    private TextView mClipboardText;
    private View mSelectionBar;
    private TextView mSelectionCount;

    private final List<File> mAllEntries = new ArrayList<>();
    private final List<File> mEntries = new ArrayList<>();
    private final Set<String> mSelectedPaths = new HashSet<>();
    private boolean mSelectionMode = false;

    private final List<File> mClipboardFiles = new ArrayList<>();
    private boolean mClipboardIsMove = false;

    private String mFilterQuery = "";
    private int mSortMode = SORT_NAME_ASC;
    private boolean mShowHidden = false;
    private boolean mGridMode = false;

    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private final SimpleDateFormat mDateFormat = new SimpleDateFormat("MMM d, yyyy HH:mm", Locale.getDefault());

    private final ActivityResultLauncher<String[]> mImportLauncher =
            registerForActivityResult(new ActivityResultContracts.OpenMultipleDocuments(), this::onImportDocuments);

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        String initialPath = null;
        String rootPath = null;
        if (getArguments() != null) {
            initialPath = getArguments().getString(EXTRA_INITIAL_PATH);
            rootPath = getArguments().getString(EXTRA_ROOT_PATH);
        }

        if (initialPath != null) {
            mCurrentDirectory = new File(initialPath);
        } else {
            Instance instance = Instances.loadSelectedInstance();
            if (instance != null) {
                mCurrentDirectory = instance.getGameDirectory();
            } else if (Tools.DIR_GAME_HOME != null) {
                mCurrentDirectory = new File(Tools.DIR_GAME_HOME);
            } else {
                mCurrentDirectory = requireContext().getFilesDir();
            }
        }

        mRootDirectory = rootPath != null ? new File(rootPath) : mCurrentDirectory;

        requireActivity().getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (mSelectionMode) {
                    exitSelectionMode();
                } else if (mSearchBar != null && mSearchBar.getVisibility() == View.VISIBLE) {
                    hideSearchBar();
                } else if (canNavigateUp()) {
                    navigateUp();
                } else {
                    setEnabled(false);
                    Tools.removeCurrentFragment(requireActivity());
                }
            }
        });
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_file_explorer, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        mTitleView = view.findViewById(R.id.file_explorer_title);
        mBreadcrumbContainer = view.findViewById(R.id.file_breadcrumb_container);
        mRecyclerView = view.findViewById(R.id.file_explorer_recycler);
        mEmptyView = view.findViewById(R.id.file_explorer_empty);

        mSearchBar = view.findViewById(R.id.file_search_bar);
        mSearchInput = view.findViewById(R.id.file_search_input);
        mClipboardBar = view.findViewById(R.id.file_clipboard_bar);
        mClipboardText = view.findViewById(R.id.file_clipboard_text);
        mSelectionBar = view.findViewById(R.id.file_selection_bar);
        mSelectionCount = view.findViewById(R.id.file_selection_count);

        applyLayoutManager();
        mAdapter = new FileAdapter();
        mRecyclerView.setAdapter(mAdapter);

        ImageButton backButton = view.findViewById(R.id.file_nav_back);
        backButton.setOnClickListener(v -> {
            if (mSelectionMode) {
                exitSelectionMode();
            } else if (canNavigateUp()) {
                navigateUp();
            } else {
                Tools.removeCurrentFragment(requireActivity());
            }
        });

        view.findViewById(R.id.file_search_clear).setOnClickListener(v -> hideSearchBar());

        mSearchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                mFilterQuery = s == null ? "" : s.toString().trim().toLowerCase(Locale.ROOT);
                applyFilterAndSort();
            }
        });

        view.findViewById(R.id.file_action_new_folder).setOnClickListener(v -> showCreateOrImportDialog());
        view.findViewById(R.id.file_action_more).setOnClickListener(v -> showToolbarOverflowMenu());

        // Clipboard bar
        view.findViewById(R.id.file_clipboard_cancel).setOnClickListener(v -> clearClipboard());
        view.findViewById(R.id.file_clipboard_paste).setOnClickListener(v -> pasteClipboard());

        // Selection bar
        view.findViewById(R.id.file_sel_all).setOnClickListener(v -> {
            if (mSelectedPaths.size() == mEntries.size()) {
                mSelectedPaths.clear();
            } else {
                for (File f : mEntries) mSelectedPaths.add(f.getAbsolutePath());
            }
            updateSelectionBar();
            mAdapter.notifyDataSetChanged();
        });
        view.findViewById(R.id.file_sel_copy).setOnClickListener(v -> {
            setClipboard(getSelectedFiles(), false);
            exitSelectionMode();
        });
        view.findViewById(R.id.file_sel_move).setOnClickListener(v -> {
            setClipboard(getSelectedFiles(), true);
            exitSelectionMode();
        });
        view.findViewById(R.id.file_sel_zip).setOnClickListener(v -> {
            List<File> selected = getSelectedFiles();
            exitSelectionMode();
            if (!selected.isEmpty()) showCompressDialog(selected);
        });
        view.findViewById(R.id.file_sel_delete).setOnClickListener(v -> {
            List<File> selected = getSelectedFiles();
            if (!selected.isEmpty()) showBulkDeleteDialog(selected);
        });
        view.findViewById(R.id.file_sel_done).setOnClickListener(v -> exitSelectionMode());

        setupQuickChips(view);
        loadDirectory(mCurrentDirectory);
    }

    @Override
    public void onDestroyView() {
        mMainHandler.removeCallbacksAndMessages(null);
        super.onDestroyView();
    }

    private void hideSearchBar() {
        mSearchInput.setText("");
        mFilterQuery = "";
        mSearchBar.setVisibility(View.GONE);
        applyFilterAndSort();
    }

    private void setupQuickChips(@NonNull View view) {
        File baseDir = mRootDirectory != null ? mRootDirectory : mCurrentDirectory;

        bindChip(view.findViewById(R.id.chip_root), baseDir);
        bindChip(view.findViewById(R.id.chip_mods), new File(baseDir, "mods"));
        bindChip(view.findViewById(R.id.chip_resourcepacks), new File(baseDir, "resourcepacks"));
        bindChip(view.findViewById(R.id.chip_saves), new File(baseDir, "saves"));
        bindChip(view.findViewById(R.id.chip_screenshots), new File(baseDir, "screenshots"));
        bindChip(view.findViewById(R.id.chip_logs), new File(baseDir, "logs"));
        bindChip(view.findViewById(R.id.chip_config), new File(baseDir, "config"));
    }

    private void bindChip(@Nullable View chip, @NonNull File targetDir) {
        if (chip == null) return;
        chip.setOnClickListener(v -> {
            FileUtils.ensureDirectorySilently(targetDir);
            loadDirectory(targetDir);
        });
    }

    private boolean canNavigateUp() {
        return mCurrentDirectory != null && mCurrentDirectory.getParentFile() != null;
    }

    private void navigateUp() {
        if (canNavigateUp()) {
            loadDirectory(mCurrentDirectory.getParentFile());
        }
    }

    public void loadDirectory(@NonNull File dir) {
        mCurrentDirectory = dir;
        mTitleView.setText(dir.getName().isEmpty() ? "/" : dir.getName());
        updateBreadcrumbs();

        mAllEntries.clear();
        File[] files = dir.listFiles();
        if (files != null) {
            mAllEntries.addAll(Arrays.asList(files));
        }
        applyFilterAndSort();
        updateClipboardBar();
    }

    private void applyFilterAndSort() {
        mEntries.clear();
        for (File f : mAllEntries) {
            if (!mShowHidden && f.getName().startsWith(".")) continue;
            if (!mFilterQuery.isEmpty() && !f.getName().toLowerCase(Locale.ROOT).contains(mFilterQuery)) continue;
            mEntries.add(f);
        }

        Collections.sort(mEntries, (a, b) -> {
            if (a.isDirectory() && !b.isDirectory()) return -1;
            if (!a.isDirectory() && b.isDirectory()) return 1;
            switch (mSortMode) {
                case SORT_NAME_DESC:
                    return b.getName().compareToIgnoreCase(a.getName());
                case SORT_SIZE_DESC:
                    return Long.compare(b.length(), a.length());
                case SORT_DATE_DESC:
                    return Long.compare(b.lastModified(), a.lastModified());
                case SORT_TYPE: {
                    int extCmp = getExtension(a.getName()).compareToIgnoreCase(getExtension(b.getName()));
                    if (extCmp != 0) return extCmp;
                    return a.getName().compareToIgnoreCase(b.getName());
                }
                case SORT_NAME_ASC:
                default:
                    return a.getName().compareToIgnoreCase(b.getName());
            }
        });

        mAdapter.notifyDataSetChanged();
        mEmptyView.setVisibility(mEntries.isEmpty() ? View.VISIBLE : View.GONE);
        mRecyclerView.setVisibility(mEntries.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void updateBreadcrumbs() {
        mBreadcrumbContainer.removeAllViews();
        if (mCurrentDirectory == null) return;

        List<File> hierarchy = new ArrayList<>();
        File curr = mCurrentDirectory;
        while (curr != null) {
            hierarchy.add(curr);
            if (mRootDirectory != null && curr.equals(mRootDirectory)) break;
            curr = curr.getParentFile();
        }
        Collections.reverse(hierarchy);

        for (int i = 0; i < hierarchy.size(); i++) {
            File f = hierarchy.get(i);
            TextView pill = new TextView(requireContext());
            pill.setBackgroundResource(R.drawable.bg_breadcrumb_pill);
            pill.setText(f.getName().isEmpty() ? "/" : f.getName());
            pill.setTextColor(ThemeColors.get(requireContext(), com.google.android.material.R.attr.colorOnSurface));
            pill.setTextSize(12);
            pill.setPadding(dp(10), dp(4), dp(10), dp(4));
            pill.setClickable(true);
            pill.setFocusable(true);
            pill.setOnClickListener(v -> loadDirectory(f));

            mBreadcrumbContainer.addView(pill);

            if (i < hierarchy.size() - 1) {
                TextView arrow = new TextView(requireContext());
                arrow.setText(" > ");
                arrow.setTextColor(ThemeColors.get(requireContext(), com.google.android.material.R.attr.colorOnSurfaceVariant));
                arrow.setTextSize(12);
                arrow.setPadding(dp(2), 0, dp(2), 0);
                mBreadcrumbContainer.addView(arrow);
            }
        }
    }

    private void applyLayoutManager() {
        if (mGridMode) {
            int spanCount = getResources().getConfiguration().orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE ? 3 : 2;
            mRecyclerView.setLayoutManager(new GridLayoutManager(requireContext(), spanCount));
        } else {
            mRecyclerView.setLayoutManager(new LinearLayoutManager(requireContext()));
        }
    }

    private void showToolbarOverflowMenu() {
        CharSequence[] items = {
                getString(R.string.files_search_hint),
                getString(R.string.files_sort),
                getString(R.string.files_multi_select),
                getString(mGridMode ? R.string.files_view_list : R.string.files_view_grid),
                getString(R.string.files_refresh),
                getString(R.string.files_open_system)
        };
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.files_title)
                .setItems(items, (dialog, which) -> {
                    switch (which) {
                        case 0:
                            if (mSearchBar.getVisibility() == View.VISIBLE) {
                                hideSearchBar();
                            } else {
                                mSearchBar.setVisibility(View.VISIBLE);
                                mSearchInput.requestFocus();
                            }
                            break;
                        case 1:
                            showSortMenu();
                            break;
                        case 2:
                            if (mSelectionMode) exitSelectionMode();
                            else {
                                mSelectionMode = true;
                                updateSelectionBar();
                                mAdapter.notifyDataSetChanged();
                            }
                            break;
                        case 3:
                            mGridMode = !mGridMode;
                            applyLayoutManager();
                            mAdapter.notifyDataSetChanged();
                            break;
                        case 4:
                            loadDirectory(mCurrentDirectory);
                            break;
                        case 5:
                            try {
                                Tools.openPath(requireContext(), mCurrentDirectory, false);
                            } catch (Throwable t) {
                                Toast.makeText(requireContext(), R.string.gamedir_open_failed, Toast.LENGTH_SHORT).show();
                            }
                            break;
                    }
                })
                .show();
    }

    private void showSortMenu() {
        CharSequence[] items = {
                getString(R.string.files_sort_name_asc),
                getString(R.string.files_sort_name_desc),
                getString(R.string.files_sort_size_desc),
                getString(R.string.files_sort_date_desc),
                getString(R.string.files_sort_type),
                getString(mShowHidden ? R.string.files_hide_hidden : R.string.files_show_hidden)
        };
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.files_sort)
                .setItems(items, (dialog, which) -> {
                    if (which == 5) {
                        mShowHidden = !mShowHidden;
                    } else {
                        mSortMode = which;
                    }
                    applyFilterAndSort();
                })
                .show();
    }

    // ------------------------------------------------------------------ selection & clipboard

    private void exitSelectionMode() {
        mSelectionMode = false;
        mSelectedPaths.clear();
        updateSelectionBar();
        mAdapter.notifyDataSetChanged();
    }

    private void toggleSelection(File file) {
        String p = file.getAbsolutePath();
        if (!mSelectedPaths.remove(p)) {
            mSelectedPaths.add(p);
        }
        updateSelectionBar();
        mAdapter.notifyDataSetChanged();
    }

    private void updateSelectionBar() {
        if (!mSelectionMode) {
            mSelectionBar.setVisibility(View.GONE);
            return;
        }
        mSelectionBar.setVisibility(View.VISIBLE);
        mSelectionCount.setText(getString(R.string.files_selected_count, mSelectedPaths.size()));
    }

    private List<File> getSelectedFiles() {
        List<File> out = new ArrayList<>();
        for (File f : mAllEntries) {
            if (mSelectedPaths.contains(f.getAbsolutePath())) out.add(f);
        }
        return out;
    }

    private void setClipboard(List<File> files, boolean isMove) {
        if (files == null || files.isEmpty()) return;
        mClipboardFiles.clear();
        mClipboardFiles.addAll(files);
        mClipboardIsMove = isMove;
        updateClipboardBar();
    }

    private void clearClipboard() {
        mClipboardFiles.clear();
        mClipboardIsMove = false;
        updateClipboardBar();
    }

    private void updateClipboardBar() {
        if (mClipboardBar == null) return;
        if (mClipboardFiles.isEmpty()) {
            mClipboardBar.setVisibility(View.GONE);
            return;
        }
        mClipboardBar.setVisibility(View.VISIBLE);
        mClipboardText.setText(getString(
                mClipboardIsMove ? R.string.files_clipboard_move : R.string.files_clipboard_copy,
                mClipboardFiles.size()));
    }

    private void pasteClipboard() {
        if (mClipboardFiles.isEmpty() || mCurrentDirectory == null) return;
        final List<File> sources = new ArrayList<>(mClipboardFiles);
        final File targetDir = mCurrentDirectory;
        final boolean isMove = mClipboardIsMove;
        Toast.makeText(requireContext(), R.string.files_working, Toast.LENGTH_SHORT).show();

        LibreApplication.sExecutorService.execute(() -> {
            int okCount = 0;
            for (File src : sources) {
                try {
                    if (!src.exists()) continue;
                    // Guard against copying/moving a folder into itself or a descendant
                    if (src.isDirectory() && isSameOrDescendant(src, targetDir)) continue;
                    File dest = uniqueDestination(targetDir, src.getName());
                    if (isMove) {
                        if (!src.renameTo(dest)) {
                            copyRecursive(src, dest);
                            deleteRecursive(src);
                        }
                    } else {
                        copyRecursive(src, dest);
                    }
                    okCount++;
                } catch (IOException ignored) {}
            }
            final int count = okCount;
            runIfAttached(() -> {
                if (isMove) clearClipboard();
                Toast.makeText(requireContext(), getString(R.string.files_done_count, count), Toast.LENGTH_SHORT).show();
                loadDirectory(mCurrentDirectory);
            });
        });
    }

    // ------------------------------------------------------------------ create / import

    private void showCreateOrImportDialog() {
        CharSequence[] options = {
                getString(R.string.files_new_folder),
                getString(R.string.files_new_file),
                getString(R.string.files_import_files)
        };
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.files_create_or_import)
                .setItems(options, (dialog, which) -> {
                    if (which == 0) showNewFolderDialog();
                    else if (which == 1) showNewFileDialog();
                    else if (which == 2) mImportLauncher.launch(new String[]{"*/*"});
                })
                .show();
    }

    private void showNewFolderDialog() {
        EditText input = new EditText(requireContext());
        input.setHint(R.string.files_new_folder_hint);
        input.setSingleLine(true);

        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.files_new_folder)
                .setView(wrapDialogPadding(input))
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    String name = input.getText().toString().trim();
                    if (!name.isEmpty()) {
                        File newDir = new File(mCurrentDirectory, name);
                        if (newDir.mkdir()) {
                            loadDirectory(mCurrentDirectory);
                        } else {
                            Toast.makeText(requireContext(), R.string.gamedir_open_failed, Toast.LENGTH_SHORT).show();
                        }
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void showNewFileDialog() {
        EditText input = new EditText(requireContext());
        input.setHint(R.string.files_new_file_hint);
        input.setSingleLine(true);

        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.files_new_file)
                .setView(wrapDialogPadding(input))
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    String name = input.getText().toString().trim();
                    if (name.isEmpty()) return;
                    File newFile = new File(mCurrentDirectory, name);
                    try {
                        if (newFile.createNewFile()) {
                            loadDirectory(mCurrentDirectory);
                            showTextEditorDialog(newFile);
                        } else {
                            Toast.makeText(requireContext(), R.string.gamedir_open_failed, Toast.LENGTH_SHORT).show();
                        }
                    } catch (IOException e) {
                        Toast.makeText(requireContext(), getString(R.string.files_save_failed, e.getMessage()), Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void onImportDocuments(@Nullable List<Uri> uris) {
        if (uris == null || uris.isEmpty() || mCurrentDirectory == null) return;
        final Context appCtx = requireContext().getApplicationContext();
        final File targetDir = mCurrentDirectory;
        Toast.makeText(requireContext(), R.string.files_working, Toast.LENGTH_SHORT).show();

        LibreApplication.sExecutorService.execute(() -> {
            int imported = 0;
            for (Uri uri : uris) {
                String name = queryDisplayName(appCtx, uri);
                File dest = uniqueDestination(targetDir, name);
                try (InputStream in = appCtx.getContentResolver().openInputStream(uri);
                     FileOutputStream out = new FileOutputStream(dest)) {
                    if (in == null) continue;
                    byte[] buf = new byte[16 * 1024];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    imported++;
                } catch (IOException ignored) {}
            }
            final int count = imported;
            runIfAttached(() -> {
                Toast.makeText(requireContext(), getString(R.string.files_done_count, count), Toast.LENGTH_SHORT).show();
                loadDirectory(mCurrentDirectory);
            });
        });
    }

    // ------------------------------------------------------------------ file actions

    private void showRenameDialog(File file) {
        EditText input = new EditText(requireContext());
        input.setText(file.getName());
        input.setSelection(file.getName().length());
        input.setSingleLine(true);

        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.files_rename)
                .setView(wrapDialogPadding(input))
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    String newName = input.getText().toString().trim();
                    if (!newName.isEmpty() && !newName.equals(file.getName())) {
                        File dest = new File(file.getParentFile(), newName);
                        if (file.renameTo(dest)) {
                            loadDirectory(mCurrentDirectory);
                        } else {
                            Toast.makeText(requireContext(), R.string.gamedir_open_failed, Toast.LENGTH_SHORT).show();
                        }
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void showDeleteDialog(File file) {
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(file.getName())
                .setMessage(getString(R.string.files_delete_confirm, file.getName()))
                .setPositiveButton(R.string.delete, (dialog, which) -> {
                    deleteRecursive(file);
                    loadDirectory(mCurrentDirectory);
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void showBulkDeleteDialog(List<File> files) {
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.delete)
                .setMessage(getString(R.string.files_delete_confirm, files.size() + " items"))
                .setPositiveButton(R.string.delete, (dialog, which) -> {
                    exitSelectionMode();
                    LibreApplication.sExecutorService.execute(() -> {
                        for (File f : files) deleteRecursive(f);
                        runIfAttached(() -> loadDirectory(mCurrentDirectory));
                    });
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void showFileContextMenu(File file) {
        String lower = file.getName().toLowerCase(Locale.ROOT);
        boolean isFile = file.isFile();
        boolean isModJar = isFile && lower.endsWith(".jar");
        boolean isDisabledMod = isFile && lower.endsWith(".jar.disabled");
        boolean isArchive = isFile && (lower.endsWith(".zip") || lower.endsWith(".jar") || lower.endsWith(".mrpack"));

        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();

        if (isModJar) {
            labels.add(getString(R.string.files_disable_mod));
            actions.add(() -> {
                File dest = new File(file.getParentFile(), file.getName() + ".disabled");
                if (file.renameTo(dest)) loadDirectory(mCurrentDirectory);
            });
        } else if (isDisabledMod) {
            labels.add(getString(R.string.files_enable_mod));
            actions.add(() -> {
                String orig = file.getName().substring(0, file.getName().length() - ".disabled".length());
                File dest = new File(file.getParentFile(), orig);
                if (file.renameTo(dest)) loadDirectory(mCurrentDirectory);
            });
        }

        if (isFile && file.length() <= MAX_EDITABLE_BYTES) {
            labels.add(getString(R.string.files_edit_as_text));
            actions.add(() -> showTextEditorDialog(file));
        }

        labels.add(getString(R.string.files_rename));
        actions.add(() -> showRenameDialog(file));

        labels.add(getString(R.string.files_copy));
        actions.add(() -> setClipboard(Collections.singletonList(file), false));

        labels.add(getString(R.string.files_move));
        actions.add(() -> setClipboard(Collections.singletonList(file), true));

        labels.add(getString(R.string.files_duplicate));
        actions.add(() -> duplicateFile(file));

        if (isArchive) {
            labels.add(getString(R.string.files_extract));
            actions.add(() -> extractArchive(file));
        }

        labels.add(getString(R.string.files_compress));
        actions.add(() -> showCompressDialog(Collections.singletonList(file)));

        labels.add(getString(R.string.files_properties));
        actions.add(() -> showPropertiesDialog(file));

        labels.add(getString(R.string.screenshot_share));
        actions.add(() -> Tools.openPath(requireContext(), file, true));

        labels.add(getString(R.string.delete));
        actions.add(() -> showDeleteDialog(file));

        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(file.getName())
                .setItems(labels.toArray(new CharSequence[0]), (dialog, which) -> actions.get(which).run())
                .show();
    }

    private void duplicateFile(File file) {
        Toast.makeText(requireContext(), R.string.files_working, Toast.LENGTH_SHORT).show();
        LibreApplication.sExecutorService.execute(() -> {
            try {
                File dest = uniqueCopyName(file);
                copyRecursive(file, dest);
                runIfAttached(() -> loadDirectory(mCurrentDirectory));
            } catch (IOException e) {
                runIfAttached(() -> Toast.makeText(requireContext(),
                        getString(R.string.files_save_failed, e.getMessage()), Toast.LENGTH_SHORT).show());
            }
        });
    }

    // ------------------------------------------------------------------ viewers & editor

    private void openFile(File file) {
        String name = file.getName().toLowerCase(Locale.ROOT);
        if (isTextFile(name)) {
            showTextEditorDialog(file);
        } else if (name.endsWith(".png") || name.endsWith(".jpg") || name.endsWith(".jpeg") || name.endsWith(".webp")) {
            showImageViewerDialog(file);
        } else {
            try {
                Tools.openPath(requireContext(), file, false);
            } catch (Throwable t) {
                Toast.makeText(requireContext(), R.string.gamedir_open_failed, Toast.LENGTH_SHORT).show();
            }
        }
    }

    private static boolean isTextFile(String lower) {
        return lower.endsWith(".txt") || lower.endsWith(".log") || lower.endsWith(".json")
                || lower.endsWith(".cfg") || lower.endsWith(".toml") || lower.endsWith(".properties")
                || lower.endsWith(".mcmeta") || lower.endsWith(".yml") || lower.endsWith(".yaml")
                || lower.endsWith(".ini") || lower.endsWith(".md") || lower.endsWith(".sh")
                || lower.endsWith(".xml") || lower.endsWith(".lang") || lower.endsWith(".json5");
    }

    private void showTextEditorDialog(File file) {
        boolean editable = file.length() <= MAX_EDITABLE_BYTES;
        LinearLayout container = new LinearLayout(requireContext());
        container.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(12);
        container.setPadding(pad, pad, pad, 0);

        if (!editable) {
            TextView warn = new TextView(requireContext());
            warn.setText(R.string.files_large_readonly);
            warn.setTextSize(12);
            warn.setTextColor(ThemeColors.error(requireContext()));
            warn.setPadding(0, 0, 0, dp(6));
            container.addView(warn);
        }

        String content;
        try (FileInputStream fis = new FileInputStream(file)) {
            int maxRead = editable ? (int) file.length() : (int) Math.min(file.length(), READONLY_PREVIEW_BYTES);
            byte[] buf = new byte[Math.max(0, maxRead)];
            int offset = 0;
            while (offset < buf.length) {
                int r = fis.read(buf, offset, buf.length - offset);
                if (r <= 0) break;
                offset += r;
            }
            content = new String(buf, 0, offset, StandardCharsets.UTF_8);
        } catch (IOException e) {
            Toast.makeText(requireContext(), "Failed to read file: " + e.getMessage(), Toast.LENGTH_SHORT).show();
            return;
        }

        ScrollView vScroll = new ScrollView(requireContext());
        HorizontalScrollView hScroll = new HorizontalScrollView(requireContext());
        hScroll.setFillViewport(true);

        if (editable) {
            EditText editor = new EditText(requireContext());
            editor.setTypeface(Typeface.MONOSPACE);
            editor.setTextSize(12);
            editor.setGravity(Gravity.TOP | Gravity.START);
            editor.setTextColor(ThemeColors.onSurface(requireContext()));
            editor.setBackground(null);
            editor.setText(content);
            hScroll.addView(editor);
            vScroll.addView(hScroll);
            container.addView(vScroll);

            new MaterialAlertDialogBuilder(requireContext())
                    .setTitle(file.getName())
                    .setView(container)
                    .setPositiveButton(R.string.files_save, (dialog, which) -> {
                        String updated = editor.getText().toString();
                        try (FileOutputStream fos = new FileOutputStream(file, false)) {
                            fos.write(updated.getBytes(StandardCharsets.UTF_8));
                            Toast.makeText(requireContext(), getString(R.string.files_saved, file.getName()), Toast.LENGTH_SHORT).show();
                            loadDirectory(mCurrentDirectory);
                        } catch (IOException e) {
                            Toast.makeText(requireContext(), getString(R.string.files_save_failed, e.getMessage()), Toast.LENGTH_SHORT).show();
                        }
                    })
                    .setNeutralButton(R.string.screenshot_share, (dialog, which) -> Tools.openPath(requireContext(), file, true))
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
        } else {
            TextView tv = new TextView(requireContext());
            tv.setTypeface(Typeface.MONOSPACE);
            tv.setTextSize(12);
            tv.setTextIsSelectable(true);
            tv.setTextColor(ThemeColors.onSurface(requireContext()));
            tv.setText(content);
            hScroll.addView(tv);
            vScroll.addView(hScroll);
            container.addView(vScroll);

            new MaterialAlertDialogBuilder(requireContext())
                    .setTitle(file.getName())
                    .setView(container)
                    .setPositiveButton(android.R.string.ok, null)
                    .setNeutralButton(R.string.screenshot_share, (dialog, which) -> Tools.openPath(requireContext(), file, true))
                    .show();
        }
    }

    private void showImageViewerDialog(File file) {
        ImageView imageView = new ImageView(requireContext());
        imageView.setAdjustViewBounds(true);
        imageView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int pad = dp(16);
        imageView.setPadding(pad, pad, pad, pad);

        Bitmap bitmap = BitmapFactory.decodeFile(file.getAbsolutePath());
        if (bitmap != null) {
            imageView.setImageBitmap(bitmap);
        }

        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(file.getName())
                .setView(imageView)
                .setPositiveButton(android.R.string.ok, null)
                .setNeutralButton(R.string.screenshot_share, (dialog, which) -> Tools.openPath(requireContext(), file, true))
                .show();
    }

    // ------------------------------------------------------------------ archive tools

    private void extractArchive(File archive) {
        String baseName = stripExtension(archive.getName());
        File outDir = uniqueDestination(mCurrentDirectory, baseName);
        Toast.makeText(requireContext(), R.string.files_working, Toast.LENGTH_SHORT).show();

        LibreApplication.sExecutorService.execute(() -> {
            int extracted = 0;
            try {
                if (!outDir.mkdirs() && !outDir.isDirectory()) {
                    throw new IOException("Cannot create " + outDir.getName());
                }
                if (org.libre.launcher.RustExtractor.isAvailable()) {
                    int rc = org.libre.launcher.RustExtractor.extractZip(
                            archive.getAbsolutePath(), outDir.getAbsolutePath());
                    if (rc >= 0) {
                        runIfAttached(() -> {
                            Toast.makeText(requireContext(), R.string.global_done, Toast.LENGTH_SHORT).show();
                            loadDirectory(mCurrentDirectory);
                        });
                        return;
                    }
                }
                String canonicalRoot = outDir.getCanonicalPath() + File.separator;
                try (ZipInputStream zis = new ZipInputStream(new BufferedInputStream(new FileInputStream(archive)))) {
                    ZipEntry entry;
                    byte[] buf = new byte[16 * 1024];
                    while ((entry = zis.getNextEntry()) != null) {
                        File outFile = new File(outDir, entry.getName());
                        String canonicalOut = outFile.getCanonicalPath();
                        // Prevent zip-slip directory traversal
                        if (!canonicalOut.startsWith(canonicalRoot) && !canonicalOut.equals(outDir.getCanonicalPath())) {
                            zis.closeEntry();
                            continue;
                        }
                        if (entry.isDirectory()) {
                            //noinspection ResultOfMethodCallIgnored
                            outFile.mkdirs();
                        } else {
                            File parent = outFile.getParentFile();
                            if (parent != null && !parent.exists()) {
                                //noinspection ResultOfMethodCallIgnored
                                parent.mkdirs();
                            }
                            try (FileOutputStream fos = new FileOutputStream(outFile)) {
                                int n;
                                while ((n = zis.read(buf)) > 0) fos.write(buf, 0, n);
                            }
                            extracted++;
                        }
                        zis.closeEntry();
                    }
                }
                final int count = extracted;
                runIfAttached(() -> {
                    Toast.makeText(requireContext(), getString(R.string.files_done_count, count), Toast.LENGTH_SHORT).show();
                    loadDirectory(mCurrentDirectory);
                });
            } catch (IOException e) {
                runIfAttached(() -> Toast.makeText(requireContext(),
                        getString(R.string.files_save_failed, e.getMessage()), Toast.LENGTH_SHORT).show());
            }
        });
    }

    private void showCompressDialog(List<File> files) {
        String defaultName = files.size() == 1 ? stripExtension(files.get(0).getName()) + ".zip" : "archive.zip";
        EditText input = new EditText(requireContext());
        input.setText(defaultName);
        input.setSingleLine(true);

        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.files_compress)
                .setView(wrapDialogPadding(input))
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    String name = input.getText().toString().trim();
                    if (name.isEmpty()) return;
                    if (!name.toLowerCase(Locale.ROOT).endsWith(".zip")) name += ".zip";
                    File destZip = uniqueDestination(mCurrentDirectory, name);
                    Toast.makeText(requireContext(), R.string.files_working, Toast.LENGTH_SHORT).show();
                    LibreApplication.sExecutorService.execute(() -> {
                        try (ZipOutputStream zos = new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(destZip)))) {
                            for (File f : files) zipRecursive(zos, f, f.getName());
                            runIfAttached(() -> {
                                Toast.makeText(requireContext(), getString(R.string.files_saved, destZip.getName()), Toast.LENGTH_SHORT).show();
                                loadDirectory(mCurrentDirectory);
                            });
                        } catch (IOException e) {
                            runIfAttached(() -> Toast.makeText(requireContext(),
                                    getString(R.string.files_save_failed, e.getMessage()), Toast.LENGTH_SHORT).show());
                        }
                    });
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private static void zipRecursive(ZipOutputStream zos, File file, String entryName) throws IOException {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children == null || children.length == 0) {
                zos.putNextEntry(new ZipEntry(entryName + "/"));
                zos.closeEntry();
            } else {
                for (File child : children) {
                    zipRecursive(zos, child, entryName + "/" + child.getName());
                }
            }
            return;
        }
        zos.putNextEntry(new ZipEntry(entryName));
        try (FileInputStream fis = new FileInputStream(file)) {
            byte[] buf = new byte[16 * 1024];
            int n;
            while ((n = fis.read(buf)) > 0) zos.write(buf, 0, n);
        }
        zos.closeEntry();
    }

    // ------------------------------------------------------------------ properties

    private void showPropertiesDialog(File file) {
        TextView info = new TextView(requireContext());
        info.setTypeface(Typeface.MONOSPACE);
        info.setTextSize(12);
        info.setTextIsSelectable(true);
        int pad = dp(18);
        info.setPadding(pad, dp(12), pad, dp(8));
        info.setTextColor(ThemeColors.onSurface(requireContext()));

        String perms = (file.canRead() ? "r" : "-") + (file.canWrite() ? "w" : "-") + (file.canExecute() ? "x" : "-");
        StringBuilder sb = new StringBuilder();
        sb.append("Path: ").append(file.getAbsolutePath()).append('\n');
        sb.append("Type: ").append(file.isDirectory() ? "Directory" : "File").append('\n');
        if (file.isFile()) {
            sb.append("Size: ").append(Formatter.formatFileSize(requireContext(), file.length()))
                    .append(" (").append(file.length()).append(" bytes)\n");
        }
        sb.append("Modified: ").append(mDateFormat.format(new Date(file.lastModified()))).append('\n');
        sb.append("Permissions: ").append(perms);
        if (file.isFile()) {
            sb.append("\nSHA-256: computing…");
        }
        info.setText(sb.toString());

        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(file.getName())
                .setView(info)
                .setPositiveButton(android.R.string.ok, null)
                .setNeutralButton(R.string.files_copy_path, (dialog, which) -> {
                    ClipboardManager cm = (ClipboardManager) requireContext().getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(ClipData.newPlainText("path", file.getAbsolutePath()));
                        Toast.makeText(requireContext(), R.string.files_path_copied, Toast.LENGTH_SHORT).show();
                    }
                })
                .show();

        if (file.isFile()) {
            String baseText = sb.substring(0, sb.indexOf("SHA-256:"));
            LibreApplication.sExecutorService.execute(() -> {
                String hash = computeSha256(file);
                runIfAttached(() -> info.setText(baseText + "SHA-256: " + hash));
            });
        }
    }

    private static String computeSha256(File file) {
        if (org.libre.launcher.RustManifestParser.isAvailable()) {
            String rustHash = org.libre.launcher.RustManifestParser.sha256Hex(file.getAbsolutePath());
            if (rustHash != null) return rustHash;
        }
        try (FileInputStream fis = new FileInputStream(file)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[16 * 1024];
            int n;
            while ((n = fis.read(buf)) > 0) md.update(buf, 0, n);
            byte[] digest = md.digest();
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) hex.append(String.format(Locale.ROOT, "%02x", b));
            return hex.toString();
        } catch (Exception e) {
            return "error";
        }
    }

    // ------------------------------------------------------------------ filesystem helpers

    private static boolean isSameOrDescendant(File src, File target) {
        try {
            String sp = src.getCanonicalPath();
            String tp = target.getCanonicalPath();
            return tp.equals(sp) || tp.startsWith(sp + File.separator);
        } catch (IOException e) {
            return false;
        }
    }

    private static void copyRecursive(File src, File dest) throws IOException {
        if (src.isDirectory()) {
            if (!dest.exists() && !dest.mkdirs()) {
                throw new IOException("Cannot create dir " + dest.getName());
            }
            File[] children = src.listFiles();
            if (children != null) {
                for (File child : children) {
                    copyRecursive(child, new File(dest, child.getName()));
                }
            }
            return;
        }
        try (FileInputStream in = new FileInputStream(src);
             FileOutputStream out = new FileOutputStream(dest)) {
            byte[] buf = new byte[16 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }

    private static void deleteRecursive(File target) {
        if (target.isDirectory()) {
            FileUtils.deleteDirectory(target);
        } else {
            //noinspection ResultOfMethodCallIgnored
            target.delete();
        }
    }

    private static File uniqueDestination(File dir, String name) {
        File candidate = new File(dir, name);
        if (!candidate.exists()) return candidate;
        String base = stripExtension(name);
        String ext = getExtension(name);
        String dotExt = ext.isEmpty() ? "" : "." + ext;
        for (int i = 1; i < 1000; i++) {
            File c = new File(dir, base + " (" + i + ")" + dotExt);
            if (!c.exists()) return c;
        }
        return candidate;
    }

    private static File uniqueCopyName(File file) {
        File parent = file.getParentFile();
        String name = file.getName();
        String base = stripExtension(name);
        String ext = file.isDirectory() ? "" : getExtension(name);
        String dotExt = ext.isEmpty() ? "" : "." + ext;
        return uniqueDestination(parent, base + "_copy" + dotExt);
    }

    private static String stripExtension(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    private static String getExtension(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 && dot < name.length() - 1 ? name.substring(dot + 1) : "";
    }

    private static String queryDisplayName(Context ctx, Uri uri) {
        try (Cursor c = ctx.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                String n = c.getString(0);
                if (n != null && !n.trim().isEmpty()) return n;
            }
        } catch (Exception ignored) {}
        return "imported_" + System.currentTimeMillis();
    }

    private View wrapDialogPadding(View child) {
        LinearLayout box = new LinearLayout(requireContext());
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        box.setPadding(pad, dp(8), pad, 0);
        box.addView(child);
        return box;
    }

    private void runIfAttached(Runnable r) {
        mMainHandler.post(() -> {
            if (isAdded() && getView() != null) r.run();
        });
    }

    private int dp(float val) {
        return Math.round(val * getResources().getDisplayMetrics().density);
    }

    // ------------------------------------------------------------------ adapter

    private class FileAdapter extends RecyclerView.Adapter<FileViewHolder> {

        @NonNull
        @Override
        public FileViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_file_card, parent, false);
            return new FileViewHolder(v);
        }

        @Override
        public void onBindViewHolder(@NonNull FileViewHolder holder, int position) {
            File file = mEntries.get(position);
            holder.nameView.setText(file.getName());

            boolean selected = mSelectionMode && mSelectedPaths.contains(file.getAbsolutePath());
            holder.checkView.setVisibility(selected ? View.VISIBLE : View.GONE);
            holder.moreView.setVisibility(mSelectionMode ? View.GONE : View.VISIBLE);
            if (selected) {
                holder.itemView.setBackgroundTintList(ColorStateList.valueOf(
                        ThemeColors.get(requireContext(), com.google.android.material.R.attr.colorPrimaryContainer)));
            } else {
                holder.itemView.setBackgroundTintList(null);
            }

            if (file.isDirectory()) {
                holder.iconView.setImageResource(R.drawable.ic_px_folder);
                File[] children = file.listFiles();
                int count = children != null ? children.length : 0;
                holder.detailsView.setText(count == 1
                        ? getString(R.string.files_items_count_one)
                        : getString(R.string.files_items_count, count));
            } else {
                String name = file.getName().toLowerCase(Locale.ROOT);
                if (name.endsWith(".jar") || name.endsWith(".jar.disabled")) {
                    holder.iconView.setImageResource(R.drawable.ic_px_java_run);
                } else if (name.endsWith(".png") || name.endsWith(".jpg") || name.endsWith(".jpeg") || name.endsWith(".webp")) {
                    holder.iconView.setImageResource(R.drawable.ic_px_image);
                } else if (name.endsWith(".zip") || name.endsWith(".mrpack")) {
                    holder.iconView.setImageResource(R.drawable.ic_px_file_dl);
                } else if (name.endsWith(".log") || name.endsWith(".txt")) {
                    holder.iconView.setImageResource(R.drawable.ic_px_sharelog);
                } else {
                    holder.iconView.setImageResource(R.drawable.ic_px_file);
                }

                String sizeStr = Formatter.formatFileSize(requireContext(), file.length());
                String dateStr = mDateFormat.format(new Date(file.lastModified()));
                holder.detailsView.setText(sizeStr + " • " + dateStr);
            }

            holder.itemView.setOnClickListener(v -> {
                if (mSelectionMode) {
                    toggleSelection(file);
                } else if (file.isDirectory()) {
                    loadDirectory(file);
                } else {
                    openFile(file);
                }
            });

            holder.moreView.setOnClickListener(v -> showFileContextMenu(file));
            holder.itemView.setOnLongClickListener(v -> {
                if (!mSelectionMode) {
                    mSelectionMode = true;
                    toggleSelection(file);
                } else {
                    showFileContextMenu(file);
                }
                return true;
            });
        }

        @Override
        public int getItemCount() {
            return mEntries.size();
        }
    }

    private static class FileViewHolder extends RecyclerView.ViewHolder {
        final ImageView iconView;
        final TextView nameView;
        final TextView detailsView;
        final ImageView checkView;
        final ImageView moreView;

        FileViewHolder(@NonNull View itemView) {
            super(itemView);
            iconView = itemView.findViewById(R.id.file_item_icon);
            nameView = itemView.findViewById(R.id.file_item_name);
            detailsView = itemView.findViewById(R.id.file_item_details);
            checkView = itemView.findViewById(R.id.file_item_check);
            moreView = itemView.findViewById(R.id.file_item_more);
        }
    }
}
