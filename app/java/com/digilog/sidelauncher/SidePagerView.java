package com.digilog.sidelauncher;

import android.content.Context;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.Scroller;

/**
 * Dependency-free horizontal swipe pager tailored for KitKat API 19.
 * Supports smooth swipe gestures with edge resistance, preserves taps for child views,
 * and remembers the active page without auto-resetting.
 */
final class SidePagerView extends ViewGroup {
    interface OnPageChangeListener {
        void onPageSelected(int index);
    }

    interface SwipeBlocker {
        boolean isSwipeBlocked();
    }

    private static final int INVALID_POINTER = -1;
    private final Scroller scroller;
    private final int touchSlop;
    private final int minFlingVel;
    private VelocityTracker velocityTracker;
    private int activePointerId = INVALID_POINTER;
    private float startX;
    private float startY;
    private float lastX;
    private boolean dragging = false;
    private int currentPage = 0;
    private int lastLayoutWidth = -1;
    private OnPageChangeListener listener;
    private SwipeBlocker swipeBlocker;

    SidePagerView(Context context) {
        super(context);
        scroller = new Scroller(context, new DecelerateInterpolator());
        ViewConfiguration vc = ViewConfiguration.get(context);
        touchSlop = Math.max(12, vc.getScaledTouchSlop());
        minFlingVel = vc.getScaledMinimumFlingVelocity();
    }

    void setOnPageChangeListener(OnPageChangeListener l) {
        this.listener = l;
    }

    void setSwipeBlocker(SwipeBlocker b) {
        this.swipeBlocker = b;
    }

    void addPage(View page) {
        addView(page, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
    }

    int getCurrentPage() {
        return currentPage;
    }

    void setCurrentPage(int index, boolean smooth) {
        int count = getChildCount();
        if (count == 0) return;
        int clamped = Math.max(0, Math.min(count - 1, index));
        boolean changed = (clamped != currentPage);
        currentPage = clamped;
        int targetX = clamped * getWidth();
        if (!scroller.isFinished()) {
            scroller.abortAnimation();
        }
        if (smooth && getWidth() > 0) {
            int dx = targetX - getScrollX();
            scroller.startScroll(getScrollX(), 0, dx, 0, 280);
            invalidate();
        } else {
            scrollTo(targetX, 0);
        }
        if (changed && listener != null) {
            listener.onPageSelected(clamped);
        }
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int w = MeasureSpec.getSize(widthMeasureSpec);
        int h = MeasureSpec.getSize(heightMeasureSpec);
        int cw = MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY);
        int ch = MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY);
        for (int i = 0; i < getChildCount(); i++) {
            getChildAt(i).measure(cw, ch);
        }
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int w = r - l;
        int h = b - t;
        for (int i = 0; i < getChildCount(); i++) {
            int left = i * w;
            getChildAt(i).layout(left, 0, left + w, h);
        }
        if (w > 0 && w != lastLayoutWidth) {
            lastLayoutWidth = w;
            if (!scroller.isFinished()) scroller.abortAnimation();
            scrollTo(currentPage * w, 0);
        }
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        if (getChildCount() <= 1) return false;
        if (swipeBlocker != null && swipeBlocker.isSwipeBlocked()) return false;
        int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_MOVE && dragging) return true;
        switch (action) {
            case MotionEvent.ACTION_DOWN:
                activePointerId = ev.getPointerId(0);
                startX = ev.getX(0);
                startY = ev.getY(0);
                lastX = startX;
                if (!scroller.isFinished()) {
                    scroller.computeScrollOffset();
                    int rem = Math.abs(scroller.getFinalX() - scroller.getCurrX());
                    scroller.abortAnimation();
                    if (rem > touchSlop) {
                        dragging = true;
                    } else {
                        scrollTo(scroller.getFinalX(), 0);
                        dragging = false;
                    }
                } else {
                    dragging = false;
                }
                initTracker(ev);
                break;
            case MotionEvent.ACTION_MOVE: {
                int idx = activePointerId == INVALID_POINTER ? -1 : ev.findPointerIndex(activePointerId);
                if (idx < 0) break;
                float x = ev.getX(idx);
                float y = ev.getY(idx);
                float dx = Math.abs(x - startX);
                float dy = Math.abs(y - startY);
                if (dx > touchSlop && dx > dy * 1.15f) {
                    dragging = true;
                    lastX = x;
                    return true;
                }
                break;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                dragging = false;
                activePointerId = INVALID_POINTER;
                recycleTracker();
                break;
            default:
                break;
        }
        return dragging;
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        if (getChildCount() <= 1) return false;
        initTracker(ev);
        int w = Math.max(1, getWidth());
        int maxScroll = Math.max(0, (getChildCount() - 1) * w);
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (!scroller.isFinished()) scroller.abortAnimation();
                activePointerId = ev.getPointerId(0);
                startX = ev.getX(0);
                lastX = startX;
                break;
            case MotionEvent.ACTION_MOVE: {
                int idx = activePointerId == INVALID_POINTER ? 0 : ev.findPointerIndex(activePointerId);
                if (idx < 0) {
                    idx = 0;
                    activePointerId = ev.getPointerId(0);
                    lastX = ev.getX(0);
                }
                float x = ev.getX(idx);
                float rawDx = lastX - x;
                lastX = x;
                int cur = getScrollX();
                if ((cur <= 0 && rawDx < 0) || (cur >= maxScroll && rawDx > 0)) {
                    rawDx *= 0.3f;
                }
                int next = Math.max(-w / 4, Math.min(maxScroll + w / 4, Math.round(cur + rawDx)));
                scrollTo(next, 0);
                break;
            }
            case MotionEvent.ACTION_CANCEL:
                recycleTracker();
                dragging = false;
                activePointerId = INVALID_POINTER;
                setCurrentPage(Math.round((float) getScrollX() / w), true);
                break;
            case MotionEvent.ACTION_UP: {
                velocityTracker.computeCurrentVelocity(1000);
                float vx = activePointerId != INVALID_POINTER
                        ? velocityTracker.getXVelocity(activePointerId)
                        : velocityTracker.getXVelocity();
                int idx = activePointerId == INVALID_POINTER ? -1 : ev.findPointerIndex(activePointerId);
                float endX = idx >= 0 ? ev.getX(idx) : lastX;
                float totalDeltaX = endX - startX;
                recycleTracker();
                dragging = false;
                activePointerId = INVALID_POINTER;

                int target = currentPage;
                if (totalDeltaX < -110f || (totalDeltaX < -touchSlop * 2 && vx < -Math.max(400, minFlingVel))) {
                    target = Math.min(getChildCount() - 1, currentPage + 1);
                } else if (totalDeltaX > 110f || (totalDeltaX > touchSlop * 2 && vx > Math.max(400, minFlingVel))) {
                    target = Math.max(0, currentPage - 1);
                } else {
                    target = Math.round((float) Math.max(0, Math.min(maxScroll, getScrollX())) / w);
                }
                setCurrentPage(target, true);
                break;
            }
            default:
                break;
        }
        return true;
    }

    @Override
    public void computeScroll() {
        if (scroller.computeScrollOffset()) {
            scrollTo(scroller.getCurrX(), scroller.getCurrY());
            postInvalidateOnAnimation();
        }
    }

    private void initTracker(MotionEvent ev) {
        if (velocityTracker == null) velocityTracker = VelocityTracker.obtain();
        velocityTracker.addMovement(ev);
    }

    private void recycleTracker() {
        if (velocityTracker != null) {
            velocityTracker.recycle();
            velocityTracker = null;
        }
    }
}
