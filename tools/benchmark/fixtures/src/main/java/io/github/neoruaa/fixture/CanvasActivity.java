package io.github.neoruaa.fixture;

import android.app.Activity;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Bundle;
import android.view.View;

/** Identical work per launch, with asymmetric markers for rotation and clipping checks. */
public final class CanvasActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        configureOrientation(getIntent());
        int slot = getPackageName().charAt(getPackageName().length() - 1) - 'a';
        int[] colors = {0xff2162ed, 0xff078560, 0xffb5442f, 0xff8332b3};
        setContentView(new View(this) {
            private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

            @Override
            protected void onDraw(Canvas canvas) {
                float w = getWidth();
                float h = getHeight();
                float r = w * .04f;
                canvas.drawColor(0xffedf2f7);
                paint.setColor(colors[slot]);
                canvas.drawRect(0, 0, w, h * .26f, paint);
                paint.setColor(0xffffffff);
                canvas.drawCircle(w * .12f, h * .16f, r, paint);
                for (int i = 0; i < 8; i++) {
                    float y = (.29f + .084f * i) * h;
                    canvas.drawRoundRect(.05f * w, y, .95f * w, y + .07f * h, r, r, paint);
                }
            }
        });
    }

    @Override
    protected void onNewIntent(android.content.Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        configureOrientation(intent);
    }

    private void configureOrientation(android.content.Intent intent) {
        int rotation = intent.getIntExtra("orientation", -1);
        if (rotation == -1 || rotation == 0 || rotation == 8) setRequestedOrientation(rotation);
    }
}
