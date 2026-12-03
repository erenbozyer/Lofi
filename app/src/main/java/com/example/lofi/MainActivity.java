package com.example.lofi;

import android.app.Activity;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.TextView;

/** Build iskeletinin derlendiğini ekranda doğrulayan giriş noktası. */
public class MainActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        TextView tv = new TextView(this);
        tv.setText("BUILD OK — Lofi");
        tv.setTextSize(20f);
        tv.setGravity(Gravity.CENTER);
        setContentView(tv);
    }
}
