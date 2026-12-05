package com.example.soundshare.surround;

import android.graphics.Color;
import android.os.Bundle;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import com.example.soundshare.R;
import com.example.soundshare.ui.surround.SurroundActivityComposeHost;

/**
 * Thin standalone Compose host for 5.1 Surround (used when {@link SurroundService}'s
 * foreground notification is tapped).
 */
public class SurroundActivity extends AppCompatActivity {

    private SurroundActivityComposeHost composeHost;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);

        boolean lightBars = getResources().getBoolean(R.bool.ss_light_bars);
        WindowInsetsControllerCompat ctrl =
                new WindowInsetsControllerCompat(getWindow(), getWindow().getDecorView());
        ctrl.setAppearanceLightStatusBars(lightBars);
        ctrl.setAppearanceLightNavigationBars(lightBars);
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);

        composeHost = new SurroundActivityComposeHost(this);
        setContentView(composeHost.createContentView());
    }

    @Override
    protected void onDestroy() {
        if (composeHost != null) {
            composeHost.dispose();
            composeHost = null;
        }
        super.onDestroy();
    }
}
