package app.spektralab;

import android.content.Context;
import android.util.AttributeSet;
import android.view.TextureView;

/**
 * A TextureView that keeps the camera preview at its true aspect ratio.
 *
 * <p>Phase 2 fix for the squashed preview: the preview buffer is landscape
 * while this page is portrait, and a bare match-parent TextureView stretches
 * the buffer to fill the screen. This view instead sizes itself to the
 * buffer's aspect ratio (set via {@link #setAspectRatio}) and centres
 * itself in the parent, so the picture is never deformed -- the leftover
 * space stays black. This is the Camera2 sample's AutoFitTextureView; the
 * behaviour is unchanged, only the name is shorter.
 *
 * <p>Note the earlier Phase 1 attempt (a transform matrix) did nothing in
 * portrait: the sample's transform only handles the 90/270-degree cases,
 * and the sample pairs it with exactly this aspect-fitting view. The
 * transform is gone; this view is the fix.
 */
public class AutoFitTextureView extends TextureView {

    private int ratioWidth = 0;
    private int ratioHeight = 0;

    public AutoFitTextureView(Context context) {
        super(context);
    }

    public AutoFitTextureView(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    /** Set the aspect ratio this view must keep (the preview buffer size). */
    public void setAspectRatio(int width, int height) {
        if (width < 0 || height < 0) {
            throw new IllegalArgumentException("Size cannot be negative.");
        }
        ratioWidth = width;
        ratioHeight = height;
        requestLayout();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec);
        final int width = MeasureSpec.getSize(widthMeasureSpec);
        final int height = MeasureSpec.getSize(heightMeasureSpec);
        if (0 == ratioWidth || 0 == ratioHeight) {
            setMeasuredDimension(width, height);
        } else if (width < height * ratioWidth / ratioHeight) {
            setMeasuredDimension(width, width * ratioHeight / ratioWidth);
        } else {
            setMeasuredDimension(height * ratioWidth / ratioHeight, height);
        }
    }
}
