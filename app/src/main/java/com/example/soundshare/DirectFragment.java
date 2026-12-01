package com.example.soundshare;

import android.graphics.Typeface;
import android.os.Bundle;
import android.view.HapticFeedbackConstants;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.RadioButton;
import android.widget.RadioGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.res.ResourcesCompat;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.fragment.app.FragmentTransaction;

/**
 * Unified Direct audio host tab consolidating Send (Stream), Receive, and Two-way (Duplex)
 * behind a 3-way segmented mode switcher while keeping all three child fragments attached
 * via show/hide so legacy callbacks and service lifecycles continue seamlessly.
 */
public class DirectFragment extends Fragment {

    public static final int MODE_SEND = 0;
    public static final int MODE_RECEIVE = 1;
    public static final int MODE_DUPLEX = 2;

    private static final String STATE_MODE = "direct_mode";
    private static final String TAG_SEND = "direct_send";
    private static final String TAG_RECEIVE = "direct_receive";
    private static final String TAG_DUPLEX = "direct_duplex";

    private RadioGroup modeGroup;
    private RadioButton segSend;
    private RadioButton segReceive;
    private RadioButton segDuplex;

    private StreamFragment streamFragment;
    private ReceiveFragment receiveFragment;
    private DuplexFragment duplexFragment;

    private int currentMode = MODE_SEND;
    private boolean suppressListener = false;

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (savedInstanceState != null) {
            currentMode = savedInstanceState.getInt(STATE_MODE, currentMode);
        }
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_direct, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View v, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(v, savedInstanceState);

        modeGroup = v.findViewById(R.id.directModeGroup);
        segSend = v.findViewById(R.id.segDirectSend);
        segReceive = v.findViewById(R.id.segDirectReceive);
        segDuplex = v.findViewById(R.id.segDirectDuplex);

        ensureChildFragments();
        applyMode(currentMode, false);

        if (modeGroup != null) {
            modeGroup.setOnCheckedChangeListener((group, checkedId) -> {
                if (suppressListener) return;
                int nextMode = MODE_SEND;
                if (checkedId == R.id.segDirectReceive) nextMode = MODE_RECEIVE;
                else if (checkedId == R.id.segDirectDuplex) nextMode = MODE_DUPLEX;

                if (nextMode != currentMode) {
                    if (getContext() != null && SettingsFragment.isHapticFeedback(getContext())) {
                        group.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    }
                    applyMode(nextMode, true);
                }
            });
        }
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt(STATE_MODE, currentMode);
    }

    private void ensureChildFragments() {
        FragmentManager fm = getChildFragmentManager();
        Fragment existingSend = fm.findFragmentByTag(TAG_SEND);
        Fragment existingReceive = fm.findFragmentByTag(TAG_RECEIVE);
        Fragment existingDuplex = fm.findFragmentByTag(TAG_DUPLEX);

        streamFragment = existingSend instanceof StreamFragment
                ? (StreamFragment) existingSend : new StreamFragment();
        receiveFragment = existingReceive instanceof ReceiveFragment
                ? (ReceiveFragment) existingReceive : new ReceiveFragment();
        duplexFragment = existingDuplex instanceof DuplexFragment
                ? (DuplexFragment) existingDuplex : new DuplexFragment();

        FragmentTransaction ft = fm.beginTransaction();
        if (existingSend != streamFragment) {
            ft.add(R.id.directChildContainer, streamFragment, TAG_SEND);
        }
        if (existingReceive != receiveFragment) {
            ft.add(R.id.directChildContainer, receiveFragment, TAG_RECEIVE);
        }
        if (existingDuplex != duplexFragment) {
            ft.add(R.id.directChildContainer, duplexFragment, TAG_DUPLEX);
        }
        Fragment active = fragmentForMode(currentMode);
        if (streamFragment == active) ft.show(streamFragment); else ft.hide(streamFragment);
        if (receiveFragment == active) ft.show(receiveFragment); else ft.hide(receiveFragment);
        if (duplexFragment == active) ft.show(duplexFragment); else ft.hide(duplexFragment);
        ft.commitNowAllowingStateLoss();
    }

    private Fragment fragmentForMode(int mode) {
        if (mode == MODE_RECEIVE) return receiveFragment;
        if (mode == MODE_DUPLEX) return duplexFragment;
        return streamFragment;
    }

    private void applyMode(int mode, boolean fromSegmentTap) {
        if (mode < MODE_SEND || mode > MODE_DUPLEX) mode = MODE_SEND;
        currentMode = mode;

        if (modeGroup != null && !fromSegmentTap) {
            suppressListener = true;
            int targetId = mode == MODE_RECEIVE ? R.id.segDirectReceive
                    : mode == MODE_DUPLEX ? R.id.segDirectDuplex
                    : R.id.segDirectSend;
            modeGroup.check(targetId);
            suppressListener = false;
        }

        updateSegmentTypography(mode);

        if (isAdded() && getView() != null && streamFragment != null
                && receiveFragment != null && duplexFragment != null) {
            Fragment active = fragmentForMode(mode);
            FragmentTransaction ft = getChildFragmentManager().beginTransaction();
            if (streamFragment == active) ft.show(streamFragment); else ft.hide(streamFragment);
            if (receiveFragment == active) ft.show(receiveFragment); else ft.hide(receiveFragment);
            if (duplexFragment == active) ft.show(duplexFragment); else ft.hide(duplexFragment);
            ft.commitAllowingStateLoss();
        }
    }

    private void updateSegmentTypography(int mode) {
        if (getContext() == null) return;
        Typeface semi = ResourcesCompat.getFont(getContext(), R.font.figtree_semibold);
        Typeface med = ResourcesCompat.getFont(getContext(), R.font.figtree_medium);
        if (segSend != null) segSend.setTypeface(mode == MODE_SEND ? semi : med);
        if (segReceive != null) segReceive.setTypeface(mode == MODE_RECEIVE ? semi : med);
        if (segDuplex != null) segDuplex.setTypeface(mode == MODE_DUPLEX ? semi : med);
    }

    public void selectMode(int mode) {
        if (mode < MODE_SEND || mode > MODE_DUPLEX) return;
        currentMode = mode;
        if (isAdded() && getView() != null) {
            applyMode(mode, false);
        }
    }

    public int getCurrentMode() {
        return currentMode;
    }

    @Nullable
    public StreamFragment getStreamFragment() {
        if (streamFragment == null && isAdded()) {
            Fragment f = getChildFragmentManager().findFragmentByTag(TAG_SEND);
            if (f instanceof StreamFragment) streamFragment = (StreamFragment) f;
        }
        return streamFragment;
    }

    @Nullable
    public ReceiveFragment getReceiveFragment() {
        if (receiveFragment == null && isAdded()) {
            Fragment f = getChildFragmentManager().findFragmentByTag(TAG_RECEIVE);
            if (f instanceof ReceiveFragment) receiveFragment = (ReceiveFragment) f;
        }
        return receiveFragment;
    }

    @Nullable
    public DuplexFragment getDuplexFragment() {
        if (duplexFragment == null && isAdded()) {
            Fragment f = getChildFragmentManager().findFragmentByTag(TAG_DUPLEX);
            if (f instanceof DuplexFragment) duplexFragment = (DuplexFragment) f;
        }
        return duplexFragment;
    }
}
