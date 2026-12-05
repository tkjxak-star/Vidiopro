"""Buat res/layout-port/activity_main.xml dari layout landscape.
Jalankan ulang setiap kali res/layout/activity_main.xml diubah:
    python3 tools/make_port_layout.py
"""
import pathlib, re

root = pathlib.Path(__file__).resolve().parent.parent / "app/src/main/res"
s = (root / "layout/activity_main.xml").read_text()

def rep(a, b, count=1):
    global s
    assert a in s, a
    s = s.replace(a, b, count)

# 1) susunan atas-bawah: viewfinder + strip di atas, panel kontrol di bawah
rep('''    <LinearLayout
        android:layout_width="match_parent"
        android:layout_height="match_parent"
        android:orientation="horizontal">''', '''    <LinearLayout
        android:layout_width="match_parent"
        android:layout_height="match_parent"
        android:orientation="vertical">''')
rep('''        <LinearLayout
            android:layout_width="0dp"
            android:layout_height="match_parent"
            android:layout_weight="1"
            android:orientation="vertical">''', '''        <LinearLayout
            android:layout_width="match_parent"
            android:layout_height="0dp"
            android:layout_weight="1"
            android:orientation="vertical">''')
rep('''        <LinearLayout
            android:layout_width="230dp"
            android:layout_height="match_parent"
            android:orientation="vertical"
            android:padding="4dp">''', '''        <LinearLayout
            android:layout_width="match_parent"
            android:layout_height="340dp"
            android:orientation="vertical"
            android:padding="4dp">''')

# 2) strip info lebih rapat agar muat di lebar potret
a = s.index('<!-- Strip info bawah -->')
b = s.index('<!-- ===================== KANAN')
strip = s[a:b]
strip = strip.replace('android:layout_marginEnd="10dp"', 'android:layout_marginEnd="6dp"')
strip = strip.replace('android:layout_marginEnd="12dp"', 'android:layout_marginEnd="6dp"')
strip = strip.replace('android:textSize="14sp" />', 'android:textSize="12sp" />', 1)
# kolom Level kecil disembunyikan (waterpass besar tetap ada di viewfinder)
strip = strip.replace('''                    <LinearLayout
                        android:layout_width="wrap_content"
                        android:layout_height="wrap_content"
                        android:orientation="vertical">
                        <TextView style="@style/InfoTitle" android:text="Level" />''', '''                    <LinearLayout
                        android:layout_width="wrap_content"
                        android:layout_height="wrap_content"
                        android:orientation="vertical"
                        android:visibility="gone">
                        <TextView style="@style/InfoTitle" android:text="Level" />''')
s = s[:a] + strip + s[b:]

out = root / "layout-port/activity_main.xml"
out.parent.mkdir(exist_ok=True)
out.write_text("<!-- DIBUAT OTOMATIS oleh tools/make_port_layout.py — jangan diedit langsung -->\n" + s.split("\n", 1)[1] if False else s)
print("ok", out)
