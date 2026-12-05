package com.example.call_log_manager;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Matrix;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.exifinterface.media.ExifInterface;

import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Full-screen preview and gallery export for one or more captured payment order photos. */
public final class PaymentPodViewerActivity extends Activity {
    static final String EXTRA_RECORD_ID = "payment_pod_record_id";
    private static final int REQUEST_WRITE_STORAGE = 7104;
    private static final int MAX_PREVIEW_SIDE = 2560;

    private final ExecutorService imageExecutor = Executors.newSingleThreadExecutor();
    private final List<PaymentTrackingStore.PodItem> validPods = new ArrayList<>();
    private String recordId = "";
    private int currentIndex = 0;
    private TextView titleView;
    private TextView pageIndicatorView;
    private Button prevButton;
    private Button nextButton;
    private ImageView imageView;
    private ProgressBar progressBar;
    private Button saveButton;
    private Bitmap currentBitmap;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        recordId = getIntent().getStringExtra(EXTRA_RECORD_ID);
        JSONObject record = PaymentTrackingStore.findRecord(this, recordId);
        if (record == null) {
            Toast.makeText(this, "Không tìm thấy khoản chuyển khoản", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        for (PaymentTrackingStore.PodItem item : PaymentTrackingStore.getPodItemsList(record)) {
            if (!item.imagePath.isEmpty() && new File(item.imagePath).isFile()) {
                validPods.add(item);
            }
        }
        if (validPods.isEmpty()) {
            String fallbackPath = record.optString("imagePath", "");
            String fallbackCode = record.optString("orderCode", "");
            if (!fallbackPath.isEmpty() && new File(fallbackPath).isFile()) {
                validPods.add(new PaymentTrackingStore.PodItem(fallbackCode, fallbackPath, 0L));
            }
        }
        if (validPods.isEmpty()) {
            Toast.makeText(this, "Ảnh POD không còn trên thiết bị", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }

        setContentView(createContentView());
        updateHeaderAndControls();
        loadPreviewForIndex(0);
    }

    private View createContentView() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.rgb(20, 20, 20));

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(16), dp(8), dp(8), dp(8));
        titleView = new TextView(this);
        titleView.setTextColor(Color.WHITE);
        titleView.setTextSize(16);
        titleView.setMaxLines(1);
        titleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        header.addView(titleView, new LinearLayout.LayoutParams(0, dp(48), 1f));
        Button closeButton = new Button(this);
        closeButton.setText("Đóng");
        closeButton.setOnClickListener(view -> finish());
        header.addView(closeButton, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            dp(48)
        ));
        root.addView(header);

        FrameLayout imageFrame = new FrameLayout(this);
        imageFrame.setBackgroundColor(Color.BLACK);
        imageView = new ImageView(this);
        imageView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        imageFrame.addView(imageView, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ));
        progressBar = new ProgressBar(this);
        FrameLayout.LayoutParams progressParams = new FrameLayout.LayoutParams(
            dp(48), dp(48), Gravity.CENTER);
        imageFrame.addView(progressBar, progressParams);
        root.addView(imageFrame, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        if (validPods.size() > 1) {
            LinearLayout navRow = new LinearLayout(this);
            navRow.setOrientation(LinearLayout.HORIZONTAL);
            navRow.setGravity(Gravity.CENTER_VERTICAL);
            navRow.setPadding(dp(16), dp(8), dp(16), dp(4));

            prevButton = new Button(this);
            prevButton.setText("◀ Trước");
            prevButton.setAllCaps(false);
            prevButton.setOnClickListener(v -> {
                if (currentIndex > 0) {
                    loadPreviewForIndex(currentIndex - 1);
                }
            });
            navRow.addView(prevButton, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(44)));

            pageIndicatorView = new TextView(this);
            pageIndicatorView.setTextColor(Color.WHITE);
            pageIndicatorView.setTextSize(14);
            pageIndicatorView.setGravity(Gravity.CENTER);
            navRow.addView(pageIndicatorView, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            nextButton = new Button(this);
            nextButton.setText("Tiếp ▶");
            nextButton.setAllCaps(false);
            nextButton.setOnClickListener(v -> {
                if (currentIndex < validPods.size() - 1) {
                    loadPreviewForIndex(currentIndex + 1);
                }
            });
            navRow.addView(nextButton, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(44)));

            root.addView(navRow);
        }

        saveButton = new Button(this);
        saveButton.setText(defaultSaveButtonText());
        saveButton.setOnClickListener(view -> requestSavePermissionIfNeeded());
        LinearLayout.LayoutParams saveParams = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(52));
        saveParams.setMargins(dp(16), dp(8), dp(16), dp(12));
        root.addView(saveButton, saveParams);

        ViewCompat.setOnApplyWindowInsetsListener(root, (view, windowInsets) -> {
            Insets insets = windowInsets.getInsets(
                WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout()
            );
            view.setPadding(insets.left, insets.top, insets.right, insets.bottom);
            return windowInsets;
        });
        root.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                v.removeOnAttachStateChangeListener(this);
                ViewCompat.requestApplyInsets(v);
            }

            @Override
            public void onViewDetachedFromWindow(View v) {}
        });
        return root;
    }

    private String defaultSaveButtonText() {
        return validPods.size() > 1
            ? ("Tải tất cả " + validPods.size() + " ảnh POD về thư viện")
            : "Tải ảnh POD về thư viện";
    }

    private void updateHeaderAndControls() {
        if (validPods.isEmpty()) return;
        PaymentTrackingStore.PodItem current = validPods.get(currentIndex);
        String prefix = validPods.size() > 1
            ? ("POD " + (currentIndex + 1) + "/" + validPods.size())
            : "POD";
        if (titleView != null) {
            titleView.setText(current.orderCode.isEmpty()
                ? (validPods.size() > 1 ? ("Ảnh " + prefix) : "Ảnh POD")
                : (prefix + " · " + current.orderCode));
        }
        if (pageIndicatorView != null) {
            pageIndicatorView.setText((currentIndex + 1) + " / " + validPods.size());
        }
        if (prevButton != null) {
            prevButton.setEnabled(currentIndex > 0);
            prevButton.setAlpha(currentIndex > 0 ? 1f : 0.4f);
        }
        if (nextButton != null) {
            nextButton.setEnabled(currentIndex < validPods.size() - 1);
            nextButton.setAlpha(currentIndex < validPods.size() - 1 ? 1f : 0.4f);
        }
    }

    private void loadPreviewForIndex(int targetIndex) {
        if (targetIndex < 0 || targetIndex >= validPods.size()) return;
        currentIndex = targetIndex;
        updateHeaderAndControls();
        final String targetPath = validPods.get(targetIndex).imagePath;
        progressBar.setVisibility(View.VISIBLE);
        imageExecutor.execute(() -> {
            Bitmap bitmap = decodePreview(new File(targetPath));
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || currentIndex != targetIndex) {
                    if (bitmap != null) bitmap.recycle();
                    return;
                }
                progressBar.setVisibility(View.GONE);
                if (bitmap == null) {
                    Toast.makeText(this, "Không đọc được ảnh POD", Toast.LENGTH_SHORT).show();
                    if (validPods.size() == 1) finish();
                } else {
                    Bitmap old = currentBitmap;
                    currentBitmap = bitmap;
                    imageView.setImageBitmap(bitmap);
                    if (old != null && !old.isRecycled()) {
                        old.recycle();
                    }
                }
            });
        });
    }

    private Bitmap decodePreview(File source) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(source.getAbsolutePath(), bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;

        int sampleSize = 1;
        while (Math.max(bounds.outWidth / sampleSize, bounds.outHeight / sampleSize)
            > MAX_PREVIEW_SIDE * 3 / 2) {
            sampleSize *= 2;
        }
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = sampleSize;
        options.inPreferredConfig = Bitmap.Config.RGB_565;
        Bitmap decoded = BitmapFactory.decodeFile(source.getAbsolutePath(), options);
        if (decoded == null) return null;

        Bitmap oriented = decoded;
        try {
            int degrees = new ExifInterface(source).getRotationDegrees();
            if (degrees != 0) {
                Matrix matrix = new Matrix();
                matrix.postRotate(degrees);
                oriented = Bitmap.createBitmap(decoded, 0, 0, decoded.getWidth(), decoded.getHeight(), matrix, true);
                if (oriented != decoded) decoded.recycle();
            }
        } catch (Exception ignored) {
            // CameraX usually stores upright pixels; keep the decoded image if EXIF is unavailable.
        }

        int longestSide = Math.max(oriented.getWidth(), oriented.getHeight());
        if (longestSide > MAX_PREVIEW_SIDE) {
            float scale = MAX_PREVIEW_SIDE / (float) longestSide;
            Bitmap scaled = Bitmap.createScaledBitmap(
                oriented,
                Math.max(1, Math.round(oriented.getWidth() * scale)),
                Math.max(1, Math.round(oriented.getHeight() * scale)),
                true
            );
            if (scaled != oriented) oriented.recycle();
            oriented = scaled;
        }
        return oriented;
    }

    private void requestSavePermissionIfNeeded() {
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P
            && ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(
                this,
                new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE},
                REQUEST_WRITE_STORAGE
            );
            return;
        }
        saveImage();
    }

    private void saveImage() {
        saveButton.setEnabled(false);
        saveButton.setText(validPods.size() > 1 ? "Đang lưu các ảnh..." : "Đang lưu ảnh...");
        final List<PaymentTrackingStore.PodItem> toSave = new ArrayList<>(validPods);
        imageExecutor.execute(() -> {
            try {
                int savedCount = 0;
                for (PaymentTrackingStore.PodItem pod : toSave) {
                    PaymentReceiptImageExporter.save(this, pod.imagePath, pod.orderCode);
                    savedCount++;
                }
                boolean markedDone = false;
                if (savedCount > 0 && recordId != null && !recordId.isEmpty()) {
                    JSONObject record = PaymentTrackingStore.findRecord(this, recordId);
                    if (record != null && "received".equals(record.optString("status"))) {
                        PaymentTrackingStore.setStatus(this, recordId, "done");
                        PaymentTrackingEventBus.notifyRecordsChanged();
                        FloatingWindowService.refreshPaymentQueueIfVisible();
                        markedDone = true;
                    }
                }

                final boolean isDoneNow = markedDone;
                final int finalSavedCount = savedCount;
                final String savedPrefix = finalSavedCount > 1
                    ? ("Đã lưu " + finalSavedCount + " ảnh POD trong Pictures/POD")
                    : "Đã lưu ảnh trong Pictures/POD";
                runOnUiThread(() -> Toast.makeText(
                    this,
                    isDoneNow
                        ? (savedPrefix + " và chuyển sang Đã xong (Done)")
                        : savedPrefix,
                    Toast.LENGTH_LONG
                ).show());
            } catch (Exception error) {
                runOnUiThread(() -> Toast.makeText(
                    this,
                    "Không lưu được ảnh: " + error.getMessage(),
                    Toast.LENGTH_LONG
                ).show());
            } finally {
                runOnUiThread(() -> {
                    if (!isFinishing() && !isDestroyed()) {
                        saveButton.setEnabled(true);
                        saveButton.setText(defaultSaveButtonText());
                    }
                });
            }
        });
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQUEST_WRITE_STORAGE) return;
        if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            saveImage();
        } else {
            Toast.makeText(this, "Chưa được cấp quyền lưu ảnh", Toast.LENGTH_SHORT).show();
        }
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onDestroy() {
        imageExecutor.shutdown();
        if (currentBitmap != null && !currentBitmap.isRecycled()) {
            currentBitmap.recycle();
            currentBitmap = null;
        }
        super.onDestroy();
    }
}
