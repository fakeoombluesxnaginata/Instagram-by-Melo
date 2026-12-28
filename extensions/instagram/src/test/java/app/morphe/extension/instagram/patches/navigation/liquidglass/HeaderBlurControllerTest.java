package app.morphe.extension.instagram.patches.navigation.liquidglass;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.view.View;
import android.widget.FrameLayout;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {35}, manifest = Config.NONE)
public class HeaderBlurControllerTest {

    @Test
    public void topShiftCompensatesUpwardWhenPaddingIncreasesAtTop() throws Exception {
        ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).create().start().resume();
        Activity activity = controller.get();
        FrameLayout page = new FrameLayout(activity);
        FrameLayout container = new FrameLayout(activity);
        final int[] scrolledY = {0};
        final int[] childTop = {0};
        FrameLayout list = new FrameLayout(activity) {
            @Override
            public boolean canScrollVertically(int direction) {
                return false;
            }

            @Override
            protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
                // Simulate LinearLayoutManager keeping existing child 0 at its prior local top.
                View child = getChildAt(0);
                if (child != null) child.layout(0, childTop[0], right - left, childTop[0] + 100);
            }

            @Override
            public void scrollBy(int x, int y) {
                scrolledY[0] += y;
                super.scrollBy(x, y);
            }
        };
        View anchor = new View(activity);
        list.addView(anchor, new FrameLayout.LayoutParams(400, 100));
        container.addView(list, new FrameLayout.LayoutParams(400, 800));
        page.addView(container, new FrameLayout.LayoutParams(400, 800));
        activity.setContentView(page);
        controller.visible();

        page.measure(
                View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY));
        page.layout(0, 80, 400, 880);

        Object shift = newTopShift(container, list);
        Method apply = shift.getClass().getDeclaredMethod("apply", View.class, int.class);
        apply.setAccessible(true);
        assertTrue((Boolean) apply.invoke(shift, page, 99));

        // Relayout after padding/margin update; onLayout keeps anchor at local top=0.
        page.measure(
                View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY));
        page.layout(0, 80, 400, 880);
        Shadows.shadowOf(activity.getMainLooper()).idle();

        // Must scroll -99 so child 0 aligns with paddingTop=99 (screen Y unchanged, scroll=0).
        assertEquals(-99, scrolledY[0]);
    }

    @Test
    public void topShiftNeverScrollsDownwardWhenListStartedAtTop() throws Exception {
        Method comp = Class.forName(HeaderBlurController.class.getName() + "$TopShift")
                .getDeclaredMethod("computeScrollCompensation", int.class, int.class, boolean.class);
        comp.setAccessible(true);

        // At top before: downward compensation (>0) must be suppressed, upward (-99) kept.
        assertEquals(0, comp.invoke(null, 99, 0, false));
        assertEquals(-99, comp.invoke(null, 0, 99, false));
        // When already scrolled down: both directions remain enabled.
        assertEquals(99, comp.invoke(null, -100, -199, true));
        assertEquals(-99, comp.invoke(null, -200, -101, true));
    }

    @Test
    public void initialTopCompensationTriggersOnlyForSingleInsetOffsetAtZero() throws Exception {
        Method check = Class.forName(HeaderBlurController.class.getName() + "$TopShift")
                .getDeclaredMethod("shouldCompensateInitialTop", int.class, int.class, int.class);
        check.setAccessible(true);

        assertEquals(true, check.invoke(null, 0, 99, 99));
        assertEquals(false, check.invoke(null, 99, 0, 99));
        assertEquals(false, check.invoke(null, 0, 500, 99));
        assertEquals(false, check.invoke(null, 0, 0, 99));
    }

    @Test
    public void topShiftIgnoresWholePageTranslationWhenScrolled() throws Exception {
        ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).create().start().resume();
        Activity activity = controller.get();
        FrameLayout page = new FrameLayout(activity);
        FrameLayout container = new FrameLayout(activity);
        final int[] scrolledY = {0};
        FrameLayout list = new FrameLayout(activity) {
            @Override
            public boolean canScrollVertically(int direction) {
                return true;
            }

            @Override
            protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
                View child = getChildAt(0);
                if (child != null) child.layout(0, -200, right - left, -100);
            }

            @Override
            public void scrollBy(int x, int y) {
                scrolledY[0] += y;
                super.scrollBy(x, y);
            }
        };
        View anchor = new View(activity);
        list.addView(anchor, new FrameLayout.LayoutParams(400, 100));
        container.addView(list, new FrameLayout.LayoutParams(400, 800));
        page.addView(container, new FrameLayout.LayoutParams(400, 800));
        activity.setContentView(page);
        controller.visible();

        page.measure(
                View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY));
        page.layout(0, 80, 400, 880);

        Object shift = newTopShift(container, list);
        Method apply = shift.getClass().getDeclaredMethod("apply", View.class, int.class);
        apply.setAccessible(true);
        assertTrue((Boolean) apply.invoke(shift, page, 99));

        // Even with page translating during transition, compensation equals -delta (-99).
        page.setTranslationY(40f);
        page.measure(
                View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY));
        page.layout(0, 80, 400, 880);
        Shadows.shadowOf(activity.getMainLooper()).idle();

        assertEquals(-99, scrolledY[0]);
    }

    @Test
    public void emptyOrInvisibleStoriesTrayHasNoVisibleChild() {
        ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).create().start().resume();
        Activity activity = controller.get();
        FrameLayout tray = new FrameLayout(activity);
        assertFalse(HeaderBlurController.hasVisibleChild(tray));

        View hiddenChild = new View(activity);
        hiddenChild.setVisibility(View.GONE);
        hiddenChild.layout(0, 0, 100, 100);
        tray.addView(hiddenChild);
        assertFalse(HeaderBlurController.hasVisibleChild(tray));

        View transparentChild = new View(activity);
        transparentChild.setAlpha(0f);
        transparentChild.layout(0, 0, 100, 100);
        tray.addView(transparentChild);
        assertFalse(HeaderBlurController.hasVisibleChild(tray));

        View visibleChild = new View(activity);
        visibleChild.layout(0, 0, 100, 100);
        tray.addView(visibleChild);
        assertTrue(HeaderBlurController.hasVisibleChild(tray));
    }

    @Test
    public void recordingGuardPreventsReentrancyAndDetectsAncestors() {
        ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).create().start().resume();
        Activity activity = controller.get();
        FrameLayout parent = new FrameLayout(activity);
        FrameLayout wrapper = new FrameLayout(activity);
        View child = new View(activity);
        View sibling = new View(activity);
        wrapper.addView(child);
        parent.addView(wrapper);
        parent.addView(sibling);

        assertFalse(HeaderBlurController.isRecording(parent));
        assertTrue(HeaderBlurController.enterRecording(child));
        try {
            assertFalse(HeaderBlurController.enterRecording(child));
            assertTrue(HeaderBlurController.isRecording(child));
            assertTrue(HeaderBlurController.isRecording(wrapper));
            assertTrue(HeaderBlurController.isRecording(parent));
            assertFalse(HeaderBlurController.isRecording(sibling));
        } finally {
            HeaderBlurController.exitRecording(child);
        }
        assertFalse(HeaderBlurController.isRecording(parent));
        assertTrue(HeaderBlurController.enterRecording(child));
        HeaderBlurController.exitRecording(child);
    }

    @Test
    public void isTabPagerMatchesViewPagerAndRecyclerView() throws Exception {
        Method isTabPager = HeaderBlurController.class.getDeclaredMethod("isTabPager", android.view.ViewGroup.class);
        isTabPager.setAccessible(true);
        Activity activity = Robolectric.buildActivity(Activity.class).create().get();
        assertFalse((Boolean) isTabPager.invoke(null, new FrameLayout(activity)));
    }

    @Test
    public void contentDirtyBelowBlurIgnoresHeaderPillAndBlurViews() {
        Activity activity = Robolectric.buildActivity(Activity.class).create().start().resume().get();
        FrameLayout page = new FrameLayout(activity);
        final boolean[] contentDirty = {false};
        View content = new View(activity) {
            @Override
            public boolean isDirty() {
                return contentDirty[0];
            }
        };
        EdgeBlurView blur = new EdgeBlurView(activity, 2f, true);
        FrameLayout wrapper = new FrameLayout(activity) {
            @Override
            public boolean isDirty() {
                return true;
            }
        };
        View pill = new View(activity) {
            @Override
            public boolean isDirty() {
                return true;
            }
        };
        wrapper.addView(pill);
        page.addView(content);
        page.addView(blur);
        page.addView(wrapper);

        // Even while pill, wrapper, blur, and page report dirty, content below blur is clean.
        page.invalidate();
        assertFalse(HeaderBlurController.contentDirtyBelowBlur(page, wrapper, blur));

        // Only a visible content sibling below blur should mark the backdrop dirty.
        contentDirty[0] = true;
        assertTrue(HeaderBlurController.contentDirtyBelowBlur(page, wrapper, blur));

        // Hidden or transparent content siblings below blur should be ignored.
        content.setAlpha(0f);
        assertFalse(HeaderBlurController.contentDirtyBelowBlur(page, wrapper, blur));
        content.setAlpha(1f);
        content.setVisibility(View.GONE);
        assertFalse(HeaderBlurController.contentDirtyBelowBlur(page, wrapper, blur));

        // Blur missing from page or at index 0 should return false safely.
        content.setVisibility(View.VISIBLE);
        assertFalse(HeaderBlurController.contentDirtyBelowBlur(page, wrapper, new View(activity)));
        FrameLayout blurFirst = new FrameLayout(activity);
        View blurAtZero = new View(activity);
        blurFirst.addView(blurAtZero);
        blurFirst.addView(new View(activity) {
            @Override
            public boolean isDirty() {
                return true;
            }
        });
        assertFalse(HeaderBlurController.contentDirtyBelowBlur(blurFirst, wrapper, blurAtZero));
    }

    @Test
    public void shouldRecordSearchBackdropSkipsCleanSettledFrames() {
        // Steady state: display list exists, same dimensions and base color, content clean.
        assertFalse(HeaderBlurController.shouldRecordSearchBackdrop(true, 540, 120, 540, 120, 0xFF000000, 0xFF000000, false));
        // Must re-record on first draw, resize, theme base change, or dirty content.
        assertTrue(HeaderBlurController.shouldRecordSearchBackdrop(false, 540, 120, 540, 120, 0xFF000000, 0xFF000000, false));
        assertTrue(HeaderBlurController.shouldRecordSearchBackdrop(true, 540, 120, 540, 140, 0xFF000000, 0xFF000000, false));
        assertTrue(HeaderBlurController.shouldRecordSearchBackdrop(true, 540, 120, 540, 120, 0xFF000000, 0xFFFFFFFF, false));
        assertTrue(HeaderBlurController.shouldRecordSearchBackdrop(true, 540, 120, 540, 120, 0xFF000000, 0xFF000000, true));
    }

    @Test
    public void touchRouterRebindsToNewLensOnSameWindowAndResetsGestureState() throws Exception {
        Activity activity = Robolectric.buildActivity(Activity.class).create().get();
        android.view.Window window = activity.getWindow();
        LiquidGlassLens first = new LiquidGlassLens(activity, new FrameLayout(activity),
                new LiquidGlassDrawable(new FrameLayout(activity), 2f, NavbarStyle::get), 2f, NavbarStyle::get);
        LiquidGlassLens second = new LiquidGlassLens(activity, new FrameLayout(activity),
                new LiquidGlassDrawable(new FrameLayout(activity), 2f, NavbarStyle::get), 2f, NavbarStyle::get);

        TouchRouter.install(window, first);
        android.view.Window.Callback proxy1 = window.getCallback();
        java.lang.reflect.InvocationHandler handler = java.lang.reflect.Proxy.getInvocationHandler(proxy1);
        java.lang.reflect.Field lensField = TouchRouter.class.getDeclaredField("lens");
        java.lang.reflect.Field trackingField = TouchRouter.class.getDeclaredField("tracking");
        java.lang.reflect.Field draggingField = TouchRouter.class.getDeclaredField("dragging");
        lensField.setAccessible(true);
        trackingField.setAccessible(true);
        draggingField.setAccessible(true);

        // Simulate a mid-gesture swap when tab_bar is recreated.
        trackingField.setBoolean(handler, true);
        draggingField.setBoolean(handler, true);
        TouchRouter.install(window, second);
        android.view.Window.Callback proxy2 = window.getCallback();

        // Same proxy stays installed, lens rebinds, and stale gesture state resets.
        assertTrue(proxy1 == proxy2);
        assertTrue(lensField.get(handler) == second);
        assertFalse(trackingField.getBoolean(handler));
        assertFalse(draggingField.getBoolean(handler));
    }

    @Test
    public void lensIgnoresDetachedTargetsOnDeferAndOpenPending() throws Exception {
        Activity activity = Robolectric.buildActivity(Activity.class).create().get();
        FrameLayout bar = new FrameLayout(activity);
        View tab = new View(activity);
        bar.addView(tab);
        LiquidGlassLens lens = new LiquidGlassLens(activity, bar,
                new LiquidGlassDrawable(bar, 2f, NavbarStyle::get), 2f, NavbarStyle::get);

        java.lang.reflect.Field pressedTabField = LiquidGlassLens.class.getDeclaredField("pressedTab");
        java.lang.reflect.Field pendingClickField = LiquidGlassLens.class.getDeclaredField("pendingClick");
        pressedTabField.setAccessible(true);
        pendingClickField.setAccessible(true);

        pressedTabField.set(lens, tab);
        assertFalse(lens.deferTapOnOtherTab());

        boolean[] clicked = {false};
        tab.setOnClickListener(v -> clicked[0] = true);
        pendingClickField.set(lens, tab);
        Method openPending = LiquidGlassLens.class.getDeclaredMethod("openPending", View.class);
        openPending.setAccessible(true);
        openPending.invoke(lens, tab);
        assertFalse(clicked[0]);
    }

    private static Object newTopShift(View container, View list) throws Exception {
        Class<?> cls = Class.forName(HeaderBlurController.class.getName() + "$TopShift");
        Constructor<?> ctor = cls.getDeclaredConstructor(View.class, View.class);
        ctor.setAccessible(true);
        return ctor.newInstance(container, list);
    }
}
