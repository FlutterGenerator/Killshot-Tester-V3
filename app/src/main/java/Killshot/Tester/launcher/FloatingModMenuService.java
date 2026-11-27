package Killshot.Tester.launcher;

import android.animation.ArgbEvaluator;
import android.animation.ValueAnimator;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.text.Html;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.text.method.DigitsKeyListener;
import android.util.Base64;
import android.util.Log;
import android.util.TypedValue;
import android.view.*;
import android.view.inputmethod.InputMethodManager;
import android.webkit.WebView;
import android.widget.*;
import java.util.Arrays;
import java.util.List;

public class FloatingModMenuService extends Service {
  public static final String TAG = "Mod_Menu";

  private static final String[] TAB_NAMES = { "Patching", "Hooking", "Void", "Field" };
  // Suffixes in getFeatureList(): Toggle, Toggle2, Toggle3...
  private static final String[] TAB_SUFFIXES = { "", "2", "3", "4", "5" };

  // Which part of a wide picture stays visible: 0 = left, 0.5 = center, 1 = right
  private static final float BACKGROUND_FOCUS_X = 0.27f;

  int TEXT_COLOR = Color.parseColor("#FFFFFF");
  int TEXT_COLOR_2 = Color.parseColor("#FFFFFF");
  int BTN_COLOR = Color.parseColor("#1C262D");
  int MENU_FEATURE_BG_COLOR = Color.parseColor("#00000000");
  int MENU_FALLBACK_BG_COLOR = Color.parseColor("#FF00145C");
  int MENU_WIDTH = 249;
  int MENU_HEIGHT = 200;
  float MENU_CORNER = 10.0f;
  int ICON_SIZE = 65;
  float ICON_ALPHA = 1.0f;
  int BtnON = Color.parseColor("#1b5e20");
  int BtnOFF = Color.parseColor("#7f0000");
  int CategoryBG = Color.parseColor("#AF1300FF");
  int SeekBarColor = Color.parseColor("#FF0A00FF");
  int SeekBarProgressColor = Color.parseColor("#FFFFFF");
  int CheckBoxColor = Color.parseColor("#FF0A00FF");
  int RadioColor = Color.parseColor("#FF0A00FF");
  String NumberTxtColor = "#FFFFFF";

  private RelativeLayout mCollapsed, mRootContainer;
  private LinearLayout mExpanded, mSettings, mCollapse;
  private final LinearLayout[] pages = new LinearLayout[TAB_SUFFIXES.length];
  private final ScrollView[] scrolls = new ScrollView[TAB_SUFFIXES.length];
  private final Button[] tabButtons = new Button[TAB_NAMES.length];
  private FrameLayout rootFrame, contentFrame;
  private WindowManager mWindowManager;
  private WindowManager.LayoutParams params;
  private Drawable menuBackground;
  private final GradientDrawable gdAnimation = new GradientDrawable();
  private ValueAnimator animator;
  private final Handler handler = new Handler();

  private int currentTab = 0;
  private boolean settingsOpen;
  private boolean stopChecking;

  native void setTitleText(TextView textView);

  native void setHeadingText(TextView textView);

  native String Icon();

  native String IconWebViewData();

  // Background picture as base64 (Menu.h)
  native String ImgBackground();

  native String[] getFeatureList();

  native String[] settingsList();

  native boolean isGameLibLoaded();

  private final Runnable visibilityChecker = new Runnable() {
    @Override
    public void run() {
      updateVisibility();
      handler.postDelayed(this, 1000);
    }
  };

  private final Runnable featureLoader = new Runnable() {
    private boolean waitingViewAdded;

    @Override
    public void run() {
      if (Preferences.loadPref && !isGameLibLoaded() && !stopChecking) {
        if (!waitingViewAdded) {
          pages[0].addView(Category(
              "Save preferences was been enabled. Waiting for game lib to be loaded...<br><br>Force load menu may not apply mods instantly. You would need to reactivate them again"));
          pages[0].addView(Button(-100, "Force load menu"));
          waitingViewAdded = true;
        }
        handler.postDelayed(this, 600);
        return;
      }
      // Call native code once, then split the result between the tabs
      String[] features = getFeatureList();
      for (int tab = 0; tab < pages.length; tab++) {
        pages[tab].removeAllViews();
        mCollapse = null;
        featureList(features, pages[tab], TAB_SUFFIXES[tab]);
      }
    }
  };

  @Override
  public void onCreate() {
    super.onCreate();
    Preferences.context = this;
    initFloating();
    startAnimation();
    handler.post(visibilityChecker);
    handler.postDelayed(featureLoader, 500);
  }

  private void initFloating() {
    rootFrame = new FrameLayout(this);
    rootFrame.setOnTouchListener(onTouchListener());
    mRootContainer = new RelativeLayout(this);
    mCollapsed = new RelativeLayout(this);
    mCollapsed.setAlpha(ICON_ALPHA);

    mExpanded = new LinearLayout(this);
    mExpanded.setVisibility(View.GONE);
    mExpanded.setOrientation(LinearLayout.VERTICAL);
    mExpanded.setLayoutParams(
        new LinearLayout.LayoutParams(dp(MENU_WIDTH), ViewGroup.LayoutParams.WRAP_CONTENT));
    menuBackground = loadMenuBackground();
    mExpanded.setBackground(menuBackground);

    // Tab pages (must exist before settings are built)
    contentFrame = new FrameLayout(this);
    contentFrame.setLayoutParams(
        new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(MENU_HEIGHT)));
    for (int i = 0; i < pages.length; i++) {
      pages[i] = new LinearLayout(this);
      pages[i].setOrientation(LinearLayout.VERTICAL);
      scrolls[i] = new ScrollView(this);
      scrolls[i].setBackgroundColor(MENU_FEATURE_BG_COLOR);
      scrolls[i].setVisibility(i == 0 ? View.VISIBLE : View.GONE);
      scrolls[i].addView(pages[i]);
      contentFrame.addView(scrolls[i], new FrameLayout.LayoutParams(
          ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    mSettings = new LinearLayout(this);
    mSettings.setOrientation(LinearLayout.VERTICAL);
    featureList(settingsList(), mSettings, "");

    // Title
    RelativeLayout titleLayout = new RelativeLayout(this);
    titleLayout.setPadding(10, 5, 10, 5);
    TextView title = new TextView(this);
    title.setTextColor(TEXT_COLOR);
    title.setTextSize(21.0f);
    title.setShadowLayer(25.0f, 0.0f, 0.0f, Color.parseColor("#FF0024FC"));
    title.setGravity(Gravity.CENTER);
    try {
      title.setTypeface(Typeface.createFromAsset(getAssets(), "killshot.mods.ttf"));
    } catch (RuntimeException e) {
      Log.w(TAG, "Font killshot.mods.ttf not found in assets", e);
    }
    RelativeLayout.LayoutParams titleParams = new RelativeLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    titleParams.addRule(RelativeLayout.CENTER_HORIZONTAL);
    titleLayout.addView(title, titleParams);
    setTitleText(title);

    // Heading
    TextView heading = new TextView(this);
    heading.setEllipsize(TextUtils.TruncateAt.MARQUEE);
    heading.setMarqueeRepeatLimit(-1);
    heading.setSingleLine(true);
    heading.setSelected(true);
    heading.setTextColor(TEXT_COLOR);
    heading.setTextSize(10.0f);
    heading.setShadowLayer(21.0f, 0.0f, 0.0f, Color.parseColor("#FFFF00EE"));
    heading.setGravity(Gravity.CENTER);
    heading.setPadding(0, 0, 0, 5);
    setHeadingText(heading);

    // Tab buttons
    LinearLayout tabBar = new LinearLayout(this);
    for (int i = 0; i < TAB_NAMES.length; i++) {
      final int tab = i;
      Button button = new Button(this);
      button.setText(TAB_NAMES[i]);
      button.setTextSize(10.0f);
      button.setAllCaps(false);
      button.setTypeface(null, Typeface.BOLD);
      button.setPadding(0, 0, 0, 0);
      button.setOnClickListener(new View.OnClickListener() {
        @Override
        public void onClick(View v) {
          closeSettings();
          showTab(tab);
        }
      });
      tabButtons[i] = button;
      tabBar.addView(button, new LinearLayout.LayoutParams(0, dp(35), 1.0f));
    }
    styleTabButtons();

    // Bottom bar
    RelativeLayout bottomBar = new RelativeLayout(this);
    bottomBar.setPadding(10, 3, 10, 3);

    Button settingsButton = bottomButton("SETTINGS", Color.parseColor("#FF0020FF"),
        new float[] { 0, 0, 60, 60, 0, 0, 0, 0 });
    settingsButton.setOnClickListener(new View.OnClickListener() {
      @Override
      public void onClick(View v) {
        if (settingsOpen) {
          closeSettings();
        } else {
          openSettings();
        }
      }
    });
    RelativeLayout.LayoutParams leftParams = new RelativeLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    leftParams.addRule(RelativeLayout.ALIGN_PARENT_LEFT);
    bottomBar.addView(settingsButton, leftParams);

    Button minimizeButton = bottomButton("MINIMIZE", Color.BLUE,
        new float[] { 60, 60, 0, 0, 0, 0, 0, 0 });
    minimizeButton.setOnClickListener(new View.OnClickListener() {
      @Override
      public void onClick(View v) {
        collapseMenu(ICON_ALPHA);
      }
    });
    RelativeLayout.LayoutParams rightParams = new RelativeLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    rightParams.addRule(RelativeLayout.ALIGN_PARENT_RIGHT);
    bottomBar.addView(minimizeButton, rightParams);

    // Window
    int windowType = Build.VERSION.SDK_INT >= 26 ? 2038 : 2002;
    params = new WindowManager.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT, windowType,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, -3);
    params.gravity = Gravity.TOP | Gravity.LEFT;
    params.x = 0;
    params.y = 100;

    rootFrame.addView(mRootContainer);
    mRootContainer.addView(mCollapsed);
    mRootContainer.addView(mExpanded);
    mCollapsed.addView(createIconView());

    mExpanded.addView(titleLayout);
    mExpanded.addView(heading);
    mExpanded.addView(tabBar);
    mExpanded.addView(contentFrame);
    mExpanded.addView(bottomBar);
    applyMenuHeight();

    mWindowManager = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
    mWindowManager.addView(rootFrame, params);
  }

  private Drawable loadMenuBackground() {
    try {
      String data = ImgBackground();
      if (data != null && data.length() > 0) {
        byte[] bytes = Base64.decode(data, Base64.DEFAULT);
        Bitmap bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
        if (bitmap != null) {
          return new CropDrawable(bitmap, BACKGROUND_FOCUS_X);
        }
      }
    } catch (UnsatisfiedLinkError e) {
      Log.w(TAG, "ImgBackground() is not in the native library, using plain background");
    } catch (IllegalArgumentException e) {
      Log.w(TAG, "ImgBackground() returned invalid base64", e);
    }
    return plainBackground();
  }

  // Fills the menu without stretching the picture (extra parts are cut off).
  // It has no intrinsic size, so the picture can't change the menu size
  private static class CropDrawable extends Drawable {
    private final Bitmap bitmap;
    private final float focusX;
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);

    CropDrawable(Bitmap bitmap, float focusX) {
      this.bitmap = bitmap;
      this.focusX = focusX;
    }

    @Override
    public void draw(Canvas canvas) {
      Rect bounds = getBounds();
      if (bounds.isEmpty())
        return;
      float scale = Math.max((float) bounds.width() / bitmap.getWidth(),
          (float) bounds.height() / bitmap.getHeight());
      int srcWidth = Math.min(bitmap.getWidth(), Math.round(bounds.width() / scale));
      int srcHeight = Math.min(bitmap.getHeight(), Math.round(bounds.height() / scale));
      int left = Math.round(bitmap.getWidth() * focusX - srcWidth / 2f);
      left = Math.max(0, Math.min(left, bitmap.getWidth() - srcWidth));
      int top = (bitmap.getHeight() - srcHeight) / 2;
      canvas.drawBitmap(bitmap, new Rect(left, top, left + srcWidth, top + srcHeight), bounds,
          paint);
    }

    @Override
    public void setAlpha(int alpha) {
      paint.setAlpha(alpha);
      invalidateSelf();
    }

    @Override
    public void setColorFilter(ColorFilter filter) {
      paint.setColorFilter(filter);
      invalidateSelf();
    }

    @Override
    public int getOpacity() {
      return PixelFormat.TRANSLUCENT;
    }
  }

  private GradientDrawable plainBackground() {
    GradientDrawable drawable = new GradientDrawable();
    drawable.setCornerRadius(MENU_CORNER);
    drawable.setColor(MENU_FALLBACK_BG_COLOR);
    drawable.setStroke(3, Color.WHITE);
    return drawable;
  }

  private View createIconView() {
    int size = dp(ICON_SIZE);
    View icon;
    String webData = IconWebViewData();
    if (webData != null) {
      WebView webView = new WebView(this);
      webView
          .loadData(
              "<html><body style=\"margin:0;padding:0\"><img src=\"" + webData + "\" width=\""
                  + ICON_SIZE + "\" height=\"" + ICON_SIZE + "\"></body></html>",
              "text/html", "utf-8");
      webView.setBackgroundColor(Color.TRANSPARENT);
      icon = webView;
    } else {
      ImageView image = new ImageView(this);
      image.setScaleType(ImageView.ScaleType.FIT_XY);
      byte[] bytes = Base64.decode(Icon(), Base64.DEFAULT);
      image.setImageBitmap(BitmapFactory.decodeByteArray(bytes, 0, bytes.length));
      icon = image;
    }
    RelativeLayout.LayoutParams iconParams = new RelativeLayout.LayoutParams(size, size);
    iconParams.topMargin = dp(10);
    icon.setLayoutParams(iconParams);
    icon.setOnTouchListener(onTouchListener());
    return icon;
  }

  private Button bottomButton(String text, int color, float[] radii) {
    Button button = new Button(this);
    button.setText(text);
    button.setTypeface(null, Typeface.BOLD_ITALIC);
    button.setTextColor(Color.WHITE);
    button.setShadowLayer(21.0f, 0.0f, 0.0f, Color.parseColor("#FFFF00EE"));
    GradientDrawable drawable = new GradientDrawable();
    drawable.setColor(color);
    drawable.setCornerRadii(radii);
    drawable.setStroke(7, Color.WHITE);
    button.setBackground(drawable);
    return button;
  }

  private void showTab(int tab) {
    currentTab = tab;
    for (int i = 0; i < scrolls.length; i++) {
      scrolls[i].setVisibility(i == tab ? View.VISIBLE : View.GONE);
    }
    styleTabButtons();
  }

  private void styleTabButtons() {
    for (int i = 0; i < tabButtons.length; i++) {
      boolean selected = i == currentTab;
      GradientDrawable drawable = new GradientDrawable();
      drawable.setStroke(selected ? 4 : 2, Color.WHITE);
      drawable.setColor(Color.parseColor(selected ? "#AA6A00FF" : "#77F6F6F6"));
      tabButtons[i].setBackground(drawable);
      tabButtons[i].setTextColor(selected ? Color.WHITE : Color.BLACK);
    }
  }

  // Settings reuse the first ScrollView
  private void openSettings() {
    if (settingsOpen)
      return;
    settingsOpen = true;
    for (int i = 0; i < scrolls.length; i++) {
      scrolls[i].setVisibility(i == 0 ? View.VISIBLE : View.GONE);
    }
    scrolls[0].removeAllViews();
    scrolls[0].addView(mSettings);
    scrolls[0].scrollTo(0, 0);
  }

  private void closeSettings() {
    if (!settingsOpen)
      return;
    settingsOpen = false;
    scrolls[0].removeAllViews();
    scrolls[0].addView(pages[0]);
    showTab(currentTab);
  }

  private void applyMenuHeight() {
    ViewGroup.LayoutParams lp = contentFrame.getLayoutParams();
    lp.height = Preferences.isExpanded ? ViewGroup.LayoutParams.WRAP_CONTENT : dp(MENU_HEIGHT);
    contentFrame.setLayoutParams(lp);
  }

  private void collapseMenu(float iconAlpha) {
    mCollapsed.setVisibility(View.VISIBLE);
    mCollapsed.setAlpha(iconAlpha);
    mExpanded.setVisibility(View.GONE);
  }

  private View.OnTouchListener onTouchListener() {
    return new View.OnTouchListener() {
      private float touchX, touchY;
      private int startX, startY;

      @Override
      public boolean onTouch(View view, MotionEvent event) {
        switch (event.getAction()) {
          case MotionEvent.ACTION_DOWN:
            startX = params.x;
            startY = params.y;
            touchX = event.getRawX();
            touchY = event.getRawY();
            return true;
          case MotionEvent.ACTION_MOVE:
            mExpanded.setAlpha(0.5f);
            mCollapsed.setAlpha(0.5f);
            params.x = startX + (int) (event.getRawX() - touchX);
            params.y = startY + (int) (event.getRawY() - touchY);
            mWindowManager.updateViewLayout(rootFrame, params);
            return true;
          case MotionEvent.ACTION_UP:
            mExpanded.setAlpha(1.0f);
            mCollapsed.setAlpha(ICON_ALPHA);
            boolean isTap = Math.abs(event.getRawX() - touchX) < 10
                && Math.abs(event.getRawY() - touchY) < 10;
            if (isTap && isViewCollapsed()) {
              mCollapsed.setVisibility(View.GONE);
              mExpanded.setVisibility(View.VISIBLE);
            }
            return true;
          case MotionEvent.ACTION_CANCEL:
            mExpanded.setAlpha(1.0f);
            mCollapsed.setAlpha(ICON_ALPHA);
            return true;
          default:
            return false;
        }
      }
    };
  }

  // Returns the tab suffix if "type" is a known widget name, otherwise null
  private static String suffixOf(String type) {
    if (type.length() == 0)
      return null;
    char last = type.charAt(type.length() - 1);
    return (last >= '2' && last <= '5') ? String.valueOf(last) : "";
  }

  private static boolean isUncounted(String type) {
    return type.equals("Collapse") || type.equals("ButtonLink") || type.equals("Category")
        || type.equals("RichTextView") || type.equals("RichWebView");
  }

  // One parser for all tabs. Numbering is counted over the whole list, so numbers don't repeat between tabs
  private void featureList(String[] list, LinearLayout page, String wantedSuffix) {
    int notCounted = 0;
    for (int i = 0; i < list.length; i++) {
      String feature = list[i];
      boolean switchedOn = false;
      if (feature.contains("True_")) {
        switchedOn = true;
        feature = feature.replaceFirst("True_", "");
      }

      boolean inCollapse = false;
      for (String s : TAB_SUFFIXES) {
        String marker = "CollapseAdd" + s + "_";
        if (feature.contains(marker)) {
          inCollapse = true;
          feature = feature.replaceFirst(marker, "");
          break;
        }
      }

      int featNum;
      String first = feature.split("_", 2)[0];
      if (first.matches("-?[0-9]+")) {
        featNum = Integer.parseInt(first);
        feature = feature.substring(first.length() + 1);
        notCounted++;
      } else {
        featNum = i - notCounted;
      }

      String[] p = feature.split("_");
      String suffix = suffixOf(p[0]);
      if (suffix == null)
        continue;
      String type = p[0].substring(0, p[0].length() - suffix.length());
      if (isUncounted(type))
        notCounted++;
      if (!suffix.equals(wantedSuffix))
        continue;

      LinearLayout target = (inCollapse && mCollapse != null) ? mCollapse : page;
      try {
        switch (type) {
          case "Toggle":
            target.addView(Switch(featNum, p[1], switchedOn));
            break;
          case "SeekBar":
            target.addView(SeekBar(featNum, p[1], Integer.parseInt(p[2]), Integer.parseInt(p[3])));
            break;
          case "Button":
            target.addView(Button(featNum, p[1]));
            break;
          case "ButtonOnOff":
            target.addView(ButtonOnOff(featNum, p[1], switchedOn));
            break;
          case "Spinner":
            target.addView(RichTextView(p[1]));
            target.addView(Spinner(featNum, p[1], p[2]));
            break;
          case "InputText":
            target.addView(TextField(featNum, p[1], false, 0));
            break;
          case "InputValue":
            if (p.length == 3) {
              target.addView(TextField(featNum, p[2], true, Integer.parseInt(p[1])));
            } else {
              target.addView(TextField(featNum, p[1], true, 0));
            }
            break;
          case "CheckBox":
            target.addView(CheckBox(featNum, p[1], switchedOn));
            break;
          case "RadioButton":
            target.addView(RadioButton(featNum, p[1], p[2]));
            break;
          case "Collapse":
            Collapse(page, p[1]);
            break;
          case "ButtonLink":
            // URL may contain "_"
            String[] link = feature.split("_", 3);
            target.addView(ButtonLink(link[1], link[2]));
            break;
          case "Category":
            target.addView(Category(p[1]));
            break;
          case "RichTextView":
            target.addView(RichTextView(feature.split("_", 2)[1]));
            break;
          case "RichWebView":
            target.addView(RichWebView(feature.split("_", 2)[1]));
            break;
          default:
            Log.w(TAG, "Unknown feature type: " + type);
            break;
        }
      } catch (ArrayIndexOutOfBoundsException e) {
        Log.e(TAG, "Bad feature string: " + list[i], e);
      } catch (NumberFormatException e) {
        Log.e(TAG, "Bad number in feature string: " + list[i], e);
      }
    }
  }

  private View Switch(final int featNum, final String featName, boolean switchedOn) {
    final Switch view = new Switch(this);
    final GradientDrawable thumb = new GradientDrawable();
    thumb.setShape(GradientDrawable.OVAL);
    thumb.setSize(35, 35);
    final GradientDrawable track = new GradientDrawable();
    track.setCornerRadius(100);
    track.setSize(3, 10);
    track.setColor(Color.WHITE);
    track.setStroke(4, Color.parseColor("#FF4F00FF"));

    view.setText(featName);
    view.setTextColor(TEXT_COLOR_2);
    view.setShadowLayer(25.0f, 0.0f, 0.0f, Color.parseColor("#FF0024FC"));
    view.setTypeface(null, Typeface.BOLD_ITALIC);
    view.setPadding(10, 10, 10, 10);
    view.setThumbDrawable(thumb);
    view.setTrackDrawable(track);
    boolean checked = Preferences.loadPrefBool(featName, featNum, switchedOn);
    styleThumb(thumb, checked);
    view.setChecked(checked);
    if (featNum == -2 && checked)
      setAnimatedBackground(true);
    view.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
      @Override
      public void onCheckedChanged(CompoundButton button, boolean isChecked) {
        styleThumb(thumb, isChecked);
        Preferences.changeFeatureBool(featName, featNum, isChecked);
        switch (featNum) {
          case -1: // Save preferences
            Preferences.with(view.getContext()).writeBoolean(-1, isChecked);
            if (!isChecked)
              Preferences.with(view.getContext()).clear();
            break;
          case -2: // Animated background
            setAnimatedBackground(isChecked);
            break;
          case -3: // Auto size
            Preferences.isExpanded = isChecked;
            applyMenuHeight();
            break;
        }
      }
    });
    return view;
  }

  private void styleThumb(GradientDrawable thumb, boolean checked) {
    int violet = Color.parseColor("#FF4F00FF");
    thumb.setColor(checked ? violet : Color.WHITE);
    thumb.setStroke(4, checked ? Color.WHITE : violet);
  }

  private void setAnimatedBackground(boolean enabled) {
    mExpanded.setBackground(enabled ? gdAnimation : menuBackground);
  }

  private CharSequence valueText(String name, String value) {
    return Html.fromHtml(name + " -> <font color='" + NumberTxtColor + "'>" + value + "</font>");
  }

  private View SeekBar(final int featNum, final String featName, final int min, int max) {
    int saved = Preferences.loadPrefInt(featName, featNum);
    LinearLayout layout = new LinearLayout(this);
    layout.setPadding(10, 5, 0, 5);
    layout.setOrientation(LinearLayout.VERTICAL);

    final TextView label = new TextView(this);
    label.setText(valueText(featName, saved == 0 ? "DEFAULT" : saved + "x"));
    label.setTextColor(TEXT_COLOR_2);
    label.setTypeface(null, Typeface.BOLD);

    SeekBar seekBar = new SeekBar(this);
    GradientDrawable thumb = new GradientDrawable();
    thumb.setShape(GradientDrawable.OVAL);
    thumb.setSize(dp(20), dp(20));
    thumb.setColor(SeekBarColor);
    thumb.setStroke(dp(3), Color.WHITE);
    seekBar.setThumb(thumb);
    seekBar.getProgressDrawable().setColorFilter(SeekBarProgressColor, PorterDuff.Mode.SRC_ATOP);
    seekBar.setPadding(25, 10, 35, 10);
    seekBar.setMax(max);
    if (Build.VERSION.SDK_INT >= 26)
      seekBar.setMin(min);
    seekBar.setProgress(saved == 0 ? min : saved);
    seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
      @Override
      public void onStartTrackingTouch(SeekBar bar) {
      }

      @Override
      public void onStopTrackingTouch(SeekBar bar) {
      }

      @Override
      public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
        if (progress < min) {
          bar.setProgress(min); // calls this listener again with a valid value
          return;
        }
        Preferences.changeFeatureInt(featName, featNum, progress);
        label.setText(valueText(featName, progress == 0 ? "DEFAULT" : progress + "x"));
      }
    });
    layout.addView(label);
    layout.addView(seekBar);
    return layout;
  }

  private GradientDrawable rounded(int color, float radius, int stroke) {
    GradientDrawable drawable = new GradientDrawable();
    drawable.setColor(color);
    drawable.setCornerRadius(radius);
    drawable.setStroke(stroke, Color.WHITE);
    return drawable;
  }

  private Button featureButton(CharSequence text) {
    Button button = new Button(this);
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    lp.setMargins(7, 5, 7, 5);
    button.setLayoutParams(lp);
    button.setTextColor(TEXT_COLOR_2);
    button.setAllCaps(false);
    button.setText(text);
    return button;
  }

  private View Button(final int featNum, final String featName) {
    Button button = featureButton(Html.fromHtml(featName));
    button.setShadowLayer(21.0f, 0.0f, 0.0f, Color.parseColor("#FF0024FC"));
    button.setBackground(rounded(Color.parseColor("#FF0A00FF"), 60, 4));
    button.setOnClickListener(new View.OnClickListener() {
      @Override
      public void onClick(View view) {
        switch (featNum) {
          case -4:
            Logcat.Save(getApplicationContext());
            break;
          case -5:
            Logcat.Clear(getApplicationContext());
            break;
          case -6:
            closeSettings();
            break;
          case -100:
            stopChecking = true;
            break;
          case -200:
            collapseMenu(0f);
            Toast.makeText(view.getContext(), "Icon hidden. Remember the hidden icon position",
                Toast.LENGTH_LONG).show();
            break;
          case -201:
            Toast.makeText(view.getContext(), "Menu service killed", Toast.LENGTH_LONG).show();
            stopSelf();
            break;
          case -203:
            menuBackground = plainBackground();
            mExpanded.setBackground(menuBackground);
            Toast.makeText(view.getContext(), "Background image removed (restart to show it again)",
                Toast.LENGTH_LONG).show();
            break;
        }
        Preferences.changeFeatureInt(featName, featNum, 0);
      }
    });
    return button;
  }

  private View ButtonLink(String name, final String url) {
    Button button = featureButton(Html.fromHtml(name));
    button.setBackground(rounded(Color.parseColor("#FF0A00FF"), 30, 7));
    button.setOnClickListener(new View.OnClickListener() {
      @Override
      public void onClick(View view) {
        Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
          startActivity(intent);
        } catch (android.content.ActivityNotFoundException e) {
          Toast.makeText(view.getContext(), "No app can open this link", Toast.LENGTH_SHORT).show();
        }
      }
    });
    return button;
  }

  private View ButtonOnOff(final int featNum, final String rawName, boolean switchedOn) {
    final String name = rawName.replace("OnOff_", "");
    final boolean[] state = { Preferences.loadPrefBool(rawName, featNum, switchedOn) };
    final Button button = featureButton("");
    styleOnOff(button, name, state[0]);
    button.setOnClickListener(new View.OnClickListener() {
      @Override
      public void onClick(View view) {
        state[0] = !state[0];
        styleOnOff(button, name, state[0]);
        Preferences.changeFeatureBool(name, featNum, state[0]);
      }
    });
    return button;
  }

  private void styleOnOff(Button button, String name, boolean on) {
    button.setText(Html.fromHtml(name + (on ? ": ON" : ": OFF")));
    button.setBackgroundColor(on ? BtnON : BtnOFF);
  }

  private View Spinner(final int featNum, String featName, String list) {
    final List<String> items = Arrays.asList(list.split(","));
    LinearLayout layout = new LinearLayout(this);
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    lp.setMargins(7, 2, 7, 5);
    layout.setOrientation(LinearLayout.VERTICAL);
    layout.setBackground(rounded(Color.BLUE, 30, 5));
    layout.setLayoutParams(lp);

    final Spinner spinner = new Spinner(this, Spinner.MODE_DROPDOWN);
    spinner.getBackground().setColorFilter(Color.WHITE, PorterDuff.Mode.SRC_ATOP);
    ArrayAdapter<String> adapter = new ArrayAdapter<>(this,
        android.R.layout.simple_spinner_dropdown_item, items);
    spinner.setAdapter(adapter);
    int saved = Preferences.loadPrefInt(featName, featNum);
    if (saved >= 0 && saved < items.size())
      spinner.setSelection(saved);
    spinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
      @Override
      public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
        Preferences.changeFeatureInt(items.get(position), featNum, position);
        if (view instanceof TextView)
          ((TextView) view).setTextColor(TEXT_COLOR_2);
      }

      @Override
      public void onNothingSelected(AdapterView<?> parent) {
      }
    });
    layout.addView(spinner, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT));
    return layout;
  }

  private View TextField(final int featNum, final String featName, final boolean numOnly,
      final int maxValue) {
    final String[] current = { "" };
    String shown;
    if (numOnly) {
      int saved = Preferences.loadPrefInt(featName, featNum);
      if (saved != 0)
        current[0] = String.valueOf(saved);
    } else {
      String saved = Preferences.loadPrefString(featName, featNum);
      if (saved != null)
        current[0] = saved;
    }
    shown = current[0].length() == 0 ? "DEFAULT" : TextUtils.htmlEncode(current[0]);

    LinearLayout layout = new LinearLayout(this);
    final Button button = featureButton(valueText(featName, shown));
    ((LinearLayout.LayoutParams) button.getLayoutParams()).setMargins(17, 15, 17, 15);
    button.setTypeface(null, Typeface.BOLD);
    button.setBackground(rounded(Color.parseColor("#FF0020FF"), 60, 4));
    button.setOnClickListener(new View.OnClickListener() {
      @Override
      public void onClick(View view) {
        showInputDialog(button, featNum, featName, numOnly, maxValue, current);
      }
    });
    layout.addView(button);
    return layout;
  }

  private void showInputDialog(final Button source, final int featNum, final String featName,
      final boolean numOnly, final int maxValue, final String[] current) {
    final AlertDialog dialog = new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
        .create();
    if (dialog.getWindow() != null) {
      dialog.getWindow().setType(Build.VERSION.SDK_INT >= 26 ? 2038 : 2002);
    }

    LinearLayout layout = new LinearLayout(this);
    layout.setOrientation(LinearLayout.VERTICAL);
    layout.setPadding(35, 50, 50, 35);
    layout.setBackground(rounded(Color.BLUE, 22, 6));

    TextView note = new TextView(this);
    note.setText(maxValue != 0
        ? "Tap set value to apply changes. Tap outside to cancel\nMax value: " + maxValue
        : "Input any value you want and tap set value");
    note.setTextColor(TEXT_COLOR_2);

    final EditText input = new EditText(this);
    input.setSingleLine(true);
    input.setWidth(dp(300));
    input.setTextColor(TEXT_COLOR_2);
    if (numOnly) {
      input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_SIGNED);
      input.setKeyListener(DigitsKeyListener.getInstance("0123456789-"));
      input.setFilters(new InputFilter[] { new InputFilter.LengthFilter(10) });
    }
    input.setText(current[0]);

    Button ok = new Button(this);
    ok.setText("set value");
    ok.setTextColor(TEXT_COLOR_2);
    ok.setBackground(rounded(Color.BLUE, 60, 3));
    ok.setOnClickListener(new View.OnClickListener() {
      @Override
      public void onClick(View view) {
        String text = input.getText().toString();
        if (numOnly) {
          int number = 0;
          if (text.length() > 0) {
            try {
              long parsed = Long.parseLong(text);
              number = (int) Math.max(Integer.MIN_VALUE, Math.min(Integer.MAX_VALUE, parsed));
            } catch (NumberFormatException e) {
              Toast.makeText(view.getContext(), "Invalid number", Toast.LENGTH_SHORT).show();
              return;
            }
          }
          if (maxValue != 0 && number > maxValue)
            number = maxValue;
          current[0] = String.valueOf(number);
          source.setText(valueText(featName, current[0]));
          Preferences.changeFeatureInt(featName, featNum, number);
        } else {
          current[0] = text;
          source.setText(valueText(featName, TextUtils.htmlEncode(text)));
          Preferences.changeFeatureString(featName, featNum, text);
        }
        InputMethodManager imm = (InputMethodManager) getSystemService(
            Context.INPUT_METHOD_SERVICE);
        imm.hideSoftInputFromWindow(input.getWindowToken(), 0);
        dialog.dismiss();
      }
    });

    layout.addView(note);
    layout.addView(input);
    layout.addView(ok);
    dialog.setView(layout);
    if (dialog.getWindow() != null) {
      dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
    }
    dialog.show();
    input.requestFocus();
  }

  private View CheckBox(final int featNum, final String featName, boolean switchedOn) {
    CheckBox checkBox = new CheckBox(this);
    checkBox.setText(featName);
    checkBox.setTextColor(TEXT_COLOR_2);
    checkBox.setShadowLayer(21.0f, 0.0f, 0.0f, Color.parseColor("#FF00F41D"));
    if (Build.VERSION.SDK_INT >= 21) {
      checkBox.setButtonTintList(ColorStateList.valueOf(CheckBoxColor));
    }
    checkBox.setChecked(Preferences.loadPrefBool(featName, featNum, switchedOn));
    checkBox.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
      @Override
      public void onCheckedChanged(CompoundButton button, boolean isChecked) {
        Preferences.changeFeatureBool(featName, featNum, isChecked);
      }
    });
    return checkBox;
  }

  private View RadioButton(final int featNum, final String featName, String list) {
    final String[] items = list.split(",");
    final TextView label = new TextView(this);
    label.setText(featName + ":");
    label.setTextColor(TEXT_COLOR_2);

    final RadioGroup group = new RadioGroup(this);
    group.setPadding(10, 5, 10, 5);
    group.setOrientation(LinearLayout.VERTICAL);
    group.addView(label); // index 0, so radio buttons start at 1

    for (final String item : items) {
      final RadioButton radio = new RadioButton(this);
      radio.setId(View.generateViewId());
      radio.setText(item);
      radio.setTextColor(Color.LTGRAY);
      if (Build.VERSION.SDK_INT >= 21) {
        radio.setButtonTintList(ColorStateList.valueOf(RadioColor));
      }
      radio.setOnClickListener(new View.OnClickListener() {
        @Override
        public void onClick(View view) {
          label.setText(Html
              .fromHtml(featName + ": <font color='" + NumberTxtColor + "'>" + item + "</font>"));
          Preferences.changeFeatureInt(featName, featNum, group.indexOfChild(radio));
        }
      });
      group.addView(radio);
    }

    int saved = Preferences.loadPrefInt(featName, featNum);
    if (saved > 0 && saved <= items.length) {
      label.setText(Html.fromHtml(
          featName + ": <font color='" + NumberTxtColor + "'>" + items[saved - 1] + "</font>"));
      group.check(group.getChildAt(saved).getId());
    }
    return group;
  }

  private void Collapse(LinearLayout parent, final String text) {
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    lp.setMargins(0, 5, 0, 0);
    LinearLayout wrapper = new LinearLayout(this);
    wrapper.setLayoutParams(lp);
    wrapper.setOrientation(LinearLayout.VERTICAL);

    final LinearLayout body = new LinearLayout(this);
    body.setPadding(0, 5, 0, 5);
    body.setOrientation(LinearLayout.VERTICAL);
    body.setVisibility(View.GONE);
    mCollapse = body;

    final TextView header = new TextView(this);
    header.setBackgroundColor(CategoryBG);
    header.setText("▽ " + text + " ▽");
    header.setGravity(Gravity.CENTER);
    header.setTextColor(TEXT_COLOR_2);
    header.setTypeface(null, Typeface.BOLD);
    header.setPadding(0, 20, 0, 20);
    header.setOnClickListener(new View.OnClickListener() {
      @Override
      public void onClick(View view) {
        boolean open = body.getVisibility() != View.VISIBLE;
        body.setVisibility(open ? View.VISIBLE : View.GONE);
        header.setText(open ? "△ " + text + " △" : "▽ " + text + " ▽");
      }
    });
    wrapper.addView(header);
    wrapper.addView(body);
    parent.addView(wrapper);
  }

  private View Category(String text) {
    TextView view = new TextView(this);
    view.setBackgroundColor(CategoryBG);
    view.setText(Html.fromHtml(text));
    view.setGravity(Gravity.CENTER);
    view.setShadowLayer(21.0f, 0.0f, 0.0f, Color.parseColor("#FF0024FC"));
    view.setTextColor(TEXT_COLOR_2);
    view.setTypeface(null, Typeface.ITALIC);
    view.setPadding(0, 5, 0, 5);
    return view;
  }

  private View RichTextView(String text) {
    TextView view = new TextView(this);
    view.setText(Html.fromHtml(text));
    view.setTextColor(TEXT_COLOR_2);
    view.setPadding(10, 5, 10, 5);
    return view;
  }

  private View RichWebView(String html) {
    WebView webView = new WebView(this);
    webView.loadData(html, "text/html", "utf-8");
    webView.setBackgroundColor(Color.TRANSPARENT);
    webView.setPadding(0, 5, 0, 5);
    return webView;
  }

  private void startAnimation() {
    final int blue = Color.parseColor("#dd0000ff");
    final int pink = Color.parseColor("#ddff00ff");
    final ArgbEvaluator evaluator = new ArgbEvaluator();
    gdAnimation.setCornerRadius(MENU_CORNER);
    gdAnimation.setOrientation(GradientDrawable.Orientation.TL_BR);
    gdAnimation.setColors(new int[] { blue, pink });
    animator = ValueAnimator.ofFloat(0.0f, 1.0f);
    animator.setDuration(10000);
    animator.setRepeatCount(ValueAnimator.INFINITE);
    animator.setRepeatMode(ValueAnimator.REVERSE);
    animator.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
      @Override
      public void onAnimationUpdate(ValueAnimator animation) {
        float f = animation.getAnimatedFraction();
        gdAnimation.setColors(new int[] { (Integer) evaluator.evaluate(f, blue, pink),
            (Integer) evaluator.evaluate(f, pink, blue) });
      }
    });
    animator.start();
  }

  @Override
  public int onStartCommand(Intent intent, int flags, int startId) {
    return Service.START_NOT_STICKY;
  }

  private boolean isViewCollapsed() {
    return rootFrame == null || mCollapsed.getVisibility() == View.VISIBLE;
  }

  private int dp(int value) {
    return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
        getResources().getDisplayMetrics());
  }

  // Hide the menu when the app is not in the foreground
  private void updateVisibility() {
    if (rootFrame == null)
      return;
    ActivityManager.RunningAppProcessInfo info = new ActivityManager.RunningAppProcessInfo();
    ActivityManager.getMyMemoryState(info);
    boolean foreground = info.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND;
    rootFrame.setVisibility(foreground ? View.VISIBLE : View.INVISIBLE);
  }

  @Override
  public void onDestroy() {
    handler.removeCallbacksAndMessages(null);
    if (animator != null)
      animator.cancel();
    if (rootFrame != null) {
      mWindowManager.removeView(rootFrame);
      rootFrame = null;
    }
    super.onDestroy();
  }

  @Override
  public void onTaskRemoved(Intent intent) {
    super.onTaskRemoved(intent);
    stopSelf();
  }

  @Override
  public IBinder onBind(Intent intent) {
    return null;
  }
}
