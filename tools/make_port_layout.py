"""Buat res/layout-port/activity_main.xml (gaya Sony Video Pro potret) dari layout landscape.
Blok previewFrame dan halaman panel (pageGrid/List/Menu/WbCustom/Focus) diambil dari
layout landscape agar semua ID tetap ada. Jalankan ulang setiap kali layout landscape diubah:
    python3 tools/make_port_layout.py
"""
import pathlib, re

root = pathlib.Path(__file__).resolve().parent.parent / "app/src/main/res"
s = (root / "layout/activity_main.xml").read_text()
lines = s.split("\n")

def block(start_pat, end_pat, start_after=0):
    i = next(n for n in range(start_after, len(lines)) if start_pat in lines[n])
    j = next(n for n in range(i, len(lines)) if end_pat in lines[n])
    return i, j

# previewFrame (AspectFrameLayout)
i, j = block("<com.cinemapro.video.ui.AspectFrameLayout", "</com.cinemapro.video.ui.AspectFrameLayout>")
preview = "\n".join(lines[i:j + 1])

# halaman panel: FrameLayout setelah "KANAN" sampai sebelum "Grab + REC"
k = next(n for n in range(len(lines)) if "KANAN" in lines[n])
pi = next(n for n in range(k, len(lines)) if lines[n].strip() == "<FrameLayout")
g = next(n for n in range(pi, len(lines)) if "Grab + REC" in lines[n])
pj = max(n for n in range(pi, g) if lines[n].strip() == "</FrameLayout>")
pages = "\n".join(lines[pi:pj + 1])
pages = pages.replace('''android:layout_height="0dp"
                android:layout_weight="1">''', '''android:layout_height="match_parent">''', 1)

def reindent(txt, frm, to):
    out = []
    for ln in txt.split("\n"):
        out.append((" " * to + ln[frm:]) if ln.startswith(" " * frm) else ln)
    return "\n".join(out)

preview = reindent(preview, 16, 12)
# potret: penggaris EV di atas baris parameter, badge di bawah info kiri atas
def sub_attr(txt, vid, old, new):
    i = txt.index(f'android:id="@+id/{vid}"')
    j = txt.index("/>", i)
    seg = txt[i:j]
    assert old in seg, (vid, old)
    return txt[:i] + seg.replace(old, new, 1) + txt[j:]
preview = sub_attr(preview, "evRuler", 'android:layout_margin="6dp"',
    'android:layout_marginStart="8dp"\n                android:layout_marginBottom="58dp"')
preview = sub_attr(preview, "txtBadge", 'android:layout_margin="6dp"',
    'android:layout_marginStart="12dp"\n                android:layout_marginTop="150dp"')
pages = reindent(pages, 12, 8)

def param(pid, label, value):
    return f'''
                    <LinearLayout
                        android:id="@+id/{pid}"
                        android:layout_width="0dp"
                        android:layout_height="wrap_content"
                        android:layout_weight="1"
                        android:background="?android:attr/selectableItemBackground"
                        android:gravity="center_horizontal"
                        android:orientation="vertical"
                        android:paddingTop="4dp"
                        android:paddingBottom="4dp">
                        <TextView
                            android:layout_width="wrap_content"
                            android:layout_height="wrap_content"
                            android:text="{label}"
                            android:textColor="@color/dim_text"
                            android:textSize="10sp" />
                        <TextView
                            android:id="@+id/{pid}V"
                            android:layout_width="wrap_content"
                            android:layout_height="wrap_content"
                            android:text="{value}"
                            android:textColor="@color/accent_text"
                            android:textSize="13sp"
                            android:textStyle="bold" />
                    </LinearLayout>'''

params = "".join([param("pShutter", "Shutter", "1/50"), param("pIso", "ISO", "100"),
                  param("pAe", "AE", "±0.0"), param("pWb", "WB", "AWB"),
                  param("pPeaking", "Peaking", "Off")])

out = f'''<?xml version="1.0" encoding="utf-8"?>
<!-- DIBUAT OTOMATIS oleh tools/make_port_layout.py — jangan edit manual. -->
<FrameLayout xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:app="http://schemas.android.com/apk/res-auto"
    android:layout_width="match_parent"
    android:layout_height="match_parent"
    android:background="@color/black">

    <LinearLayout
        android:layout_width="match_parent"
        android:layout_height="match_parent"
        android:orientation="vertical">

        <!-- ============ VIEWFINDER + overlay ============ -->
        <FrameLayout
            android:layout_width="match_parent"
            android:layout_height="0dp"
            android:layout_weight="1"
            android:background="@color/black">

{preview}

            <!-- bar atas: sisa waktu · proyek · baterai -->
            <LinearLayout
                android:layout_width="match_parent"
                android:layout_height="wrap_content"
                android:layout_gravity="top"
                android:gravity="center_vertical"
                android:orientation="horizontal"
                android:paddingStart="12dp"
                android:paddingTop="6dp"
                android:paddingEnd="12dp">
                <TextView
                    android:id="@+id/infoMem"
                    android:layout_width="wrap_content"
                    android:layout_height="wrap_content"
                    android:text="—"
                    android:textColor="@color/white"
                    android:textSize="11sp" />
                <TextView
                    android:id="@+id/txtProjPort"
                    android:layout_width="0dp"
                    android:layout_height="wrap_content"
                    android:layout_weight="1"
                    android:ellipsize="end"
                    android:gravity="center"
                    android:singleLine="true"
                    android:text=""
                    android:textColor="@color/dim_text"
                    android:textSize="11sp" />
                <TextView
                    android:id="@+id/infoBattery"
                    android:layout_width="wrap_content"
                    android:layout_height="wrap_content"
                    android:text="—"
                    android:textColor="@color/white"
                    android:textSize="11sp" />
            </LinearLayout>

            <!-- kiri atas: status, timecode, format -->
            <LinearLayout
                android:layout_width="wrap_content"
                android:layout_height="wrap_content"
                android:layout_gravity="top|start"
                android:layout_marginStart="12dp"
                android:layout_marginTop="28dp"
                android:orientation="vertical">
                <TextView
                    android:id="@+id/txtStby"
                    android:layout_width="wrap_content"
                    android:layout_height="wrap_content"
                    android:text="Stby"
                    android:textColor="@color/white"
                    android:textSize="12sp" />
                <TextView
                    android:id="@+id/txtTimecode"
                    android:layout_width="wrap_content"
                    android:layout_height="wrap_content"
                    android:fontFamily="monospace"
                    android:text="00:00:00:00"
                    android:textColor="@color/white"
                    android:textSize="24sp" />
                <TextView
                    android:id="@+id/txtFmt"
                    android:layout_width="wrap_content"
                    android:layout_height="wrap_content"
                    android:text="1920x1080P"
                    android:textColor="@color/white"
                    android:textSize="11sp" />
                <TextView
                    android:id="@+id/txtFps"
                    android:layout_width="wrap_content"
                    android:layout_height="wrap_content"
                    android:text="29.97fps"
                    android:textColor="@color/white"
                    android:textSize="11sp" />
                <LinearLayout
                    android:layout_width="wrap_content"
                    android:layout_height="wrap_content"
                    android:orientation="horizontal">
                    <TextView
                        android:id="@+id/infoMode"
                        android:layout_width="wrap_content"
                        android:layout_height="wrap_content"
                        android:text="SDR"
                        android:textColor="@color/dim_text"
                        android:textSize="11sp" />
                    <TextView
                        android:layout_width="wrap_content"
                        android:layout_height="wrap_content"
                        android:text="  ·  "
                        android:textColor="@color/dim_text"
                        android:textSize="11sp" />
                    <TextView
                        android:id="@+id/infoFormat"
                        android:layout_width="wrap_content"
                        android:layout_height="wrap_content"
                        android:text="H.264"
                        android:textColor="@color/dim_text"
                        android:textSize="11sp" />
                </LinearLayout>
            </LinearLayout>

            <!-- kanan atas: level + meter stereo -->
            <LinearLayout
                android:layout_width="wrap_content"
                android:layout_height="wrap_content"
                android:layout_gravity="top|end"
                android:layout_marginTop="28dp"
                android:layout_marginEnd="12dp"
                android:gravity="end"
                android:orientation="vertical">
                <TextView
                    android:layout_width="wrap_content"
                    android:layout_height="wrap_content"
                    android:text="Level"
                    android:textColor="@color/dim_text"
                    android:textSize="10sp" />
                <com.cinemapro.video.ui.LevelView
                    android:id="@+id/levelMini"
                    android:layout_width="64dp"
                    android:layout_height="14dp"
                    android:layout_marginBottom="6dp" />
                <TextView
                    android:layout_width="wrap_content"
                    android:layout_height="wrap_content"
                    android:text="Stereo"
                    android:textColor="@color/dim_text"
                    android:textSize="10sp" />
                <com.cinemapro.video.ui.AudioMeterView
                    android:id="@+id/audioMeter"
                    android:layout_width="96dp"
                    android:layout_height="22dp" />
            </LinearLayout>

            <!-- pemberitahuan kecil (Lock dll.) -->
            <TextView
                android:id="@+id/txtNote"
                android:layout_width="wrap_content"
                android:layout_height="wrap_content"
                android:layout_gravity="bottom|center_horizontal"
                android:layout_marginBottom="100dp"
                android:background="@drawable/note_bg"
                android:paddingStart="10dp"
                android:paddingTop="4dp"
                android:paddingEnd="10dp"
                android:paddingBottom="4dp"
                android:textColor="@color/white"
                android:textSize="11sp"
                android:visibility="gone" />

            <!-- bawah: parameter eksposur -->
            <LinearLayout
                android:layout_width="match_parent"
                android:layout_height="wrap_content"
                android:layout_gravity="bottom"
                android:background="#66000000"
                android:orientation="horizontal">{params}
            </LinearLayout>
        </FrameLayout>

        <!-- ============ PANEL BAWAH ============ -->
        <LinearLayout
            android:layout_width="match_parent"
            android:layout_height="wrap_content"
            android:background="#FF1E1E1E"
            android:orientation="vertical"
            android:paddingStart="12dp"
            android:paddingTop="8dp"
            android:paddingEnd="12dp"
            android:paddingBottom="12dp">

            <!-- baris 1: Auto · zoom W—T · Lock -->
            <LinearLayout
                android:layout_width="match_parent"
                android:layout_height="44dp"
                android:gravity="center_vertical"
                android:orientation="horizontal">
                <TextView
                    android:id="@+id/btnAuto"
                    android:layout_width="58dp"
                    android:layout_height="32dp"
                    android:background="@drawable/pill_bg"
                    android:gravity="center"
                    android:text="Auto"
                    android:textColor="@color/white"
                    android:textSize="12sp" />
                <TextView
                    android:layout_width="wrap_content"
                    android:layout_height="wrap_content"
                    android:layout_marginStart="10dp"
                    android:text="W"
                    android:textColor="@color/white"
                    android:textSize="13sp" />
                <com.cinemapro.video.ui.ZoomRockerView
                    android:id="@+id/zoomRockerH"
                    android:layout_width="0dp"
                    android:layout_height="36dp"
                    android:layout_weight="1" />
                <TextView
                    android:layout_width="wrap_content"
                    android:layout_height="wrap_content"
                    android:layout_marginEnd="10dp"
                    android:text="T"
                    android:textColor="@color/white"
                    android:textSize="13sp" />
                <TextView
                    android:id="@+id/btnLock"
                    android:layout_width="58dp"
                    android:layout_height="32dp"
                    android:background="@drawable/pill_bg"
                    android:gravity="center"
                    android:text="Lock"
                    android:textColor="@color/white"
                    android:textSize="12sp" />
            </LinearLayout>

            <!-- baris 2: rotasi · lensa · mm · menu -->
            <LinearLayout
                android:layout_width="match_parent"
                android:layout_height="44dp"
                android:layout_marginTop="4dp"
                android:gravity="center_vertical"
                android:orientation="horizontal">
                <TextView
                    android:id="@+id/btnRotLock"
                    android:layout_width="40dp"
                    android:layout_height="32dp"
                    android:background="@drawable/pill_bg"
                    android:gravity="center"
                    android:text="⟳"
                    android:textColor="@color/white"
                    android:textSize="15sp" />
                <TextView
                    android:id="@+id/btnLensId"
                    android:layout_width="wrap_content"
                    android:layout_height="32dp"
                    android:layout_marginStart="10dp"
                    android:background="@drawable/pill_bg"
                    android:gravity="center"
                    android:paddingStart="12dp"
                    android:paddingEnd="12dp"
                    android:text="ID 0"
                    android:textColor="@color/accent_text"
                    android:textSize="12sp" />
                <TextView
                    android:id="@+id/txtMmPort"
                    android:layout_width="0dp"
                    android:layout_height="wrap_content"
                    android:layout_weight="1"
                    android:gravity="center"
                    android:text="26 mm"
                    android:textColor="@color/white"
                    android:textSize="14sp" />
                <TextView
                    android:id="@+id/btnMenuPort"
                    android:layout_width="wrap_content"
                    android:layout_height="32dp"
                    android:background="@drawable/pill_bg"
                    android:gravity="center"
                    android:paddingStart="12dp"
                    android:paddingEnd="12dp"
                    android:text="MENU  ☰"
                    android:textColor="@color/white"
                    android:textSize="12sp" />
            </LinearLayout>

            <!-- baris 3: DISP · Grab · REC · AF/MF -->
            <LinearLayout
                android:layout_width="match_parent"
                android:layout_height="88dp"
                android:layout_marginTop="6dp"
                android:gravity="center_vertical"
                android:orientation="horizontal">
                <TextView
                    android:id="@+id/btnDisp"
                    android:layout_width="52dp"
                    android:layout_height="32dp"
                    android:background="@drawable/pill_bg"
                    android:gravity="center"
                    android:text="DISP"
                    android:textColor="@color/accent_text"
                    android:textSize="11sp" />
                <Space
                    android:layout_width="0dp"
                    android:layout_height="1dp"
                    android:layout_weight="1" />
                <TextView
                    android:id="@+id/btnGrab"
                    android:layout_width="50dp"
                    android:layout_height="50dp"
                    android:background="@drawable/pill_bg"
                    android:gravity="center"
                    android:text="⛶"
                    android:textColor="@color/white"
                    android:textSize="16sp" />
                <FrameLayout
                    android:layout_width="80dp"
                    android:layout_height="80dp"
                    android:layout_marginStart="18dp"
                    android:layout_marginEnd="18dp">
                    <View
                        android:id="@+id/btnRecord"
                        android:layout_width="match_parent"
                        android:layout_height="match_parent"
                        android:background="@drawable/btn_record"
                        android:clickable="true"
                        android:contentDescription="Rekam"
                        android:focusable="true" />
                    <TextView
                        android:id="@+id/txtRecLabel"
                        android:layout_width="wrap_content"
                        android:layout_height="wrap_content"
                        android:layout_gravity="center"
                        android:text="REC"
                        android:textColor="@color/rec_red"
                        android:textSize="12sp"
                        android:textStyle="bold" />
                </FrameLayout>
                <LinearLayout
                    android:layout_width="wrap_content"
                    android:layout_height="wrap_content"
                    android:orientation="vertical">
                    <TextView
                        android:id="@+id/btnAfPort"
                        android:layout_width="52dp"
                        android:layout_height="26dp"
                        android:gravity="center"
                        android:text="▸ AF"
                        android:textColor="@color/accent_text"
                        android:textSize="12sp" />
                    <TextView
                        android:id="@+id/btnMfPort"
                        android:layout_width="52dp"
                        android:layout_height="26dp"
                        android:gravity="center"
                        android:text="MF"
                        android:textColor="@color/white"
                        android:textSize="12sp" />
                </LinearLayout>
                <Space
                    android:layout_width="0dp"
                    android:layout_height="1dp"
                    android:layout_weight="1" />
            </LinearLayout>

            <!-- tidak dipakai di potret (tetap ada untuk binding) -->
            <TextView
                android:id="@+id/btnFiles"
                android:layout_width="wrap_content"
                android:layout_height="wrap_content"
                android:visibility="gone" />
            <ImageView
                android:id="@+id/imgThumb"
                android:layout_width="1dp"
                android:layout_height="1dp"
                android:contentDescription="Klip terakhir"
                android:visibility="gone" />
        </LinearLayout>
    </LinearLayout>

    <!-- ============ SHEET: halaman panel (list/menu/fokus) ============ -->
    <FrameLayout
        android:id="@+id/sheet"
        android:layout_width="match_parent"
        android:layout_height="380dp"
        android:layout_gravity="bottom"
        android:background="#F2161616"
        android:clickable="true"
        android:focusable="true"
        android:padding="6dp"
        android:visibility="gone">

{pages}
    </FrameLayout>

    <TextView
        android:id="@+id/txtMessage"
        android:layout_width="wrap_content"
        android:layout_height="wrap_content"
        android:layout_gravity="center"
        android:background="@drawable/panel_bg"
        android:gravity="center"
        android:padding="16dp"
        android:text="@string/permission_needed"
        android:textColor="@color/white"
        android:visibility="gone" />
</FrameLayout>
'''

# cek semua ID landscape ada
ids_land = set(re.findall(r'@\+id/(\w+)', s))
ids_port = re.findall(r'@\+id/(\w+)', out)
missing = ids_land - set(ids_port)
dups = {x for x in ids_port if ids_port.count(x) > 1}
assert not missing, f"ID hilang: {missing}"
assert not dups, f"ID ganda: {dups}"
(root / "layout-port").mkdir(exist_ok=True)
(root / "layout-port/activity_main.xml").write_text(out)
print("OK", len(out.split(chr(10))), "baris; port-only:", sorted(set(ids_port) - ids_land))
