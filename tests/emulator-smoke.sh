#!/usr/bin/env bash

set -Eeuo pipefail

API_LEVEL="${1:-30}"
DIAG_DIR="dist/diagnostics"
mkdir -p "$DIAG_DIR"

capture_diagnostics() {
    local exit_code=$?
    echo "--- EXIT TRAP: Capturing diagnostics (Exit code: $exit_code) ---"
    timeout 10s adb -s emulator-5554 logcat -d > "$DIAG_DIR/logcat_full_api${API_LEVEL}.txt" || true
    timeout 10s adb -s emulator-5554 shell screencap -p /sdcard/screen.png || true
    timeout 10s adb -s emulator-5554 pull /sdcard/screen.png "$DIAG_DIR/screen_api${API_LEVEL}.png" || true
    timeout 10s adb -s emulator-5554 shell dumpsys window > "$DIAG_DIR/dumpsys_window_api${API_LEVEL}.txt" || true
    timeout 10s adb -s emulator-5554 shell dumpsys activity top > "$DIAG_DIR/dumpsys_activity_top_api${API_LEVEL}.txt" || true
    echo "Diagnostics capture complete."
}
trap capture_diagnostics EXIT ERR

if [ -n "${ANDROID_HOME:-}" ]; then
    export PATH=$PATH:$ANDROID_HOME/emulator
fi
echo "KVM check:"
emulator -accel-check || true

timeout 10s adb -s emulator-5554 shell input keyevent 82 || true
timeout 60s adb -s emulator-5554 install -r dist/Media-Organizer.apk

# 模擬器自己的桌面偶爾會沒回應，跳出的系統視窗會蓋住畫面；我們的閃退另外從記錄檢查
timeout 10s adb -s emulator-5554 shell settings put global hide_error_dialogs 1 || true

# 之後會清空記錄，先留下開機階段的
timeout 20s adb -s emulator-5554 logcat -d > "$DIAG_DIR/logcat_boot_api${API_LEVEL}.txt" || true

CRASH_FOUND=false

for run_idx in {1..5}; do
   echo "--- Cold start run $run_idx ---"
   timeout 10s adb -s emulator-5554 logcat -c || true
   timeout 10s adb -s emulator-5554 shell am force-stop tw.mediaorganizer || true
   sleep 2

   timeout 30s adb -s emulator-5554 shell am start -W tw.mediaorganizer/.MainActivity
   sleep 30

   PID=$(timeout 10s adb -s emulator-5554 shell pidof tw.mediaorganizer | tr -d '\r\n' | awk '{print $1}' || true)
   if [ -z "$PID" ]; then
     echo "Process tw.mediaorganizer is not running on run $run_idx!"
     CRASH_FOUND=true
     break
   fi

   # Check Settings via UIAutomator
   timeout 10s adb -s emulator-5554 shell uiautomator dump /data/local/tmp/window_dump.xml
   timeout 10s adb -s emulator-5554 shell cat /data/local/tmp/window_dump.xml > window_dump_start.xml
   cp window_dump_start.xml "$DIAG_DIR/window_dump_start_run${run_idx}_api${API_LEVEL}.xml"
   timeout 10s adb -s emulator-5554 shell screencap -p /sdcard/screen.png || true
   timeout 10s adb -s emulator-5554 pull /sdcard/screen.png "$DIAG_DIR/screen_start_run${run_idx}_api${API_LEVEL}.png" || true

   if grep -q "btn_settings" window_dump_start.xml; then
       echo "PASS: Settings button found on screen."
       # Use uiautomator to get bounds of Settings instead of hardcoded coordinates
       BOUNDS=$(grep -oP 'resource-id="tw.mediaorganizer:id/btn_settings".*?bounds="\K[^"]+' window_dump_start.xml || echo "")
       if [ -n "$BOUNDS" ]; then
           # parse bounds [x1,y1][x2,y2]
           X1=$(echo $BOUNDS | grep -oP '^\[\K\d+')
           Y1=$(echo $BOUNDS | grep -oP '^\[\d+,\K\d+')
           X2=$(echo $BOUNDS | grep -oP '\]\[\K\d+')
           Y2=$(echo $BOUNDS | grep -oP '\]\[\d+,\K\d+')
           CX=$(( (X1 + X2) / 2 ))
           CY=$(( (Y1 + Y2) / 2 ))
           timeout 10s adb -s emulator-5554 shell input tap $CX $CY
       else
           echo "ERROR: Settings button bounds not found."
           exit 1
       fi
   else
       echo "ERROR: Settings button not found on screen."
       exit 1
   fi

   sleep 5

   # Verify inside Settings
   timeout 10s adb -s emulator-5554 shell uiautomator dump /data/local/tmp/window_dump.xml
   timeout 10s adb -s emulator-5554 shell cat /data/local/tmp/window_dump.xml > window_dump_settings.xml
   cp window_dump_settings.xml "$DIAG_DIR/window_dump_settings_run${run_idx}_api${API_LEVEL}.xml"
   timeout 10s adb -s emulator-5554 shell screencap -p /sdcard/screen.png || true
   timeout 10s adb -s emulator-5554 pull /sdcard/screen.png "$DIAG_DIR/screen_settings_run${run_idx}_api${API_LEVEL}.png" || true

   if grep -q "掃描範圍" window_dump_settings.xml || grep -q "分析選項" window_dump_settings.xml || grep -q "選擇來源資料夾" window_dump_settings.xml; then
        echo "PASS: Setting page confirmed open."
   else
        echo "ERROR: Setting page NOT open."
        exit 1
   fi

   if grep -q "btn_back" window_dump_settings.xml; then
       BOUNDS=$(grep -oP 'resource-id="tw.mediaorganizer:id/btn_back".*?bounds="\K[^"]+' window_dump_settings.xml || echo "")
       if [ -n "$BOUNDS" ]; then
           X1=$(echo $BOUNDS | grep -oP '^\[\K\d+')
           Y1=$(echo $BOUNDS | grep -oP '^\[\d+,\K\d+')
           X2=$(echo $BOUNDS | grep -oP '\]\[\K\d+')
           Y2=$(echo $BOUNDS | grep -oP '\]\[\d+,\K\d+')
           CX=$(( (X1 + X2) / 2 ))
           CY=$(( (Y1 + Y2) / 2 ))
           timeout 10s adb -s emulator-5554 shell input tap $CX $CY
       else
           echo "ERROR: Back button bounds not found."
           exit 1
       fi
   else
       echo "ERROR: Back button not found on screen."
       exit 1
   fi
   sleep 5

   timeout 10s adb -s emulator-5554 logcat -d --pid="$PID" > "$DIAG_DIR/logcat_run_${run_idx}_api${API_LEVEL}.txt" || true
   CRASH=$(timeout 10s adb -s emulator-5554 logcat -d | grep -E "FATAL EXCEPTION" || true)

   if [[ -n "$CRASH" ]]; then
      echo "Crash detected on run $run_idx: $CRASH"
      CRASH_FOUND=true
      break
   fi

   timeout 10s adb -s emulator-5554 shell input keyevent 3 || true # HOME
   sleep 5
   timeout 10s adb -s emulator-5554 shell input keyevent 4 || true # BACK to make sure we do not stick
   timeout 30s adb -s emulator-5554 shell am start -W tw.mediaorganizer/.MainActivity
   sleep 5

   timeout 10s adb -s emulator-5554 shell uiautomator dump /data/local/tmp/window_dump.xml
   timeout 10s adb -s emulator-5554 shell cat /data/local/tmp/window_dump.xml > window_dump_restore.xml
   cp window_dump_restore.xml "$DIAG_DIR/window_dump_restore_run${run_idx}_api${API_LEVEL}.xml"
   timeout 10s adb -s emulator-5554 shell screencap -p /sdcard/screen.png || true
   timeout 10s adb -s emulator-5554 pull /sdcard/screen.png "$DIAG_DIR/screen_restore_run${run_idx}_api${API_LEVEL}.png" || true
   if grep -q "btn_settings" window_dump_restore.xml; then
       echo "PASS: Main Activity survived background restore."
   else
       echo "ERROR: Main Activity NOT correctly restored."
       exit 1
   fi
done

# ---- 影片共用片段：推入測試影片、實際掃描，驗證 MediaCodec 取樣與比對 ----
dump_ui() {
   local out="$1"
   for attempt in 1 2 3 4 5; do
      if timeout 20s adb -s emulator-5554 shell uiautomator dump /data/local/tmp/window_dump.xml >/dev/null 2>&1 \
         && timeout 10s adb -s emulator-5554 shell cat /data/local/tmp/window_dump.xml > "$out" \
         && grep -q "hierarchy" "$out"; then
         return 0
      fi
      sleep 2
   done
   return 1
}
tap_text() {
   local text="$1" xml="$2"
   local bounds
   bounds=$(grep -oP "text=\"$text\"[^>]*?bounds=\"\K[^\"]+" "$xml" | head -1 || true)
   if [ -z "$bounds" ]; then echo "ERROR: '$text' not found on screen."; return 1; fi
   local x1 y1 x2 y2
   x1=$(echo "$bounds" | grep -oP '^\[\K\d+'); y1=$(echo "$bounds" | grep -oP '^\[\d+,\K\d+')
   x2=$(echo "$bounds" | grep -oP '\]\[\K\d+'); y2=$(echo "$bounds" | grep -oP '\]\[\d+,\K\d+')
   timeout 10s adb -s emulator-5554 shell input tap $(( (x1 + x2) / 2 )) $(( (y1 + y2) / 2 ))
}

if [[ "$CRASH_FOUND" != "true" ]]; then
   echo "--- Video shared-segment scan ---"
   MO_DIR=/storage/emulated/0/Movies/mo_smoke
   timeout 10s adb -s emulator-5554 shell mkdir -p "$MO_DIR"
   rescan_videos() {
      for f in tests/fixtures/videos/*.mp4; do
         timeout 10s adb -s emulator-5554 shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE \
            -d "file://$MO_DIR/$(basename "$f")" >/dev/null 2>&1 || true
      done
      # 舊版系統不要重掃整個儲存空間：會和 Google Play 服務的索引互鎖，媒體庫好幾分鐘都不能用
      if [ "$API_LEVEL" -ge 33 ]; then
         timeout 30s adb -s emulator-5554 shell content call --uri content://media --method scan_volume --arg external_primary >/dev/null 2>&1 || true
      fi
   }
   for f in tests/fixtures/videos/*.mp4; do
      # 先推到暫存區，再以 shell 複製到共用儲存空間：寫入經過 FUSE，關檔時 MediaProvider 會自動掃描
      timeout 60s adb -s emulator-5554 push "$f" /data/local/tmp/ >/dev/null
      timeout 30s adb -s emulator-5554 shell cp "/data/local/tmp/$(basename "$f")" "$MO_DIR/"
   done
   rescan_videos
   # 等系統媒體掃描器讀完檔案（長度、大小都有值）；app 只會列出大小大於 0 的檔案
   VIDEO_ROWS=0
   for attempt in $(seq 1 60); do
      timeout 10s adb -s emulator-5554 shell content query --uri content://media/external/video/media \
         --projection _display_name:_size:duration > "$DIAG_DIR/mediastore_api${API_LEVEL}.txt" 2>&1 || true
      VIDEO_ROWS=$(grep "mo_" "$DIAG_DIR/mediastore_api${API_LEVEL}.txt" | grep -E "_size=[1-9]" | grep -cE "duration=[1-9]" || true)
      [ "$VIDEO_ROWS" -ge 7 ] && break
      # Android 11 模擬器開機後的系統掃描偶爾會把媒體庫資料庫鎖死，不會自己恢復：重新啟動媒體庫服務
      # （此時 app 還沒有相簿權限，也還沒開始掃描）
      if [ "$API_LEVEL" -lt 33 ] && [ $((attempt % 20)) -eq 12 ]; then
         echo "MediaStore stuck (attempt $attempt); restarting the media provider."
         timeout 20s adb -s emulator-5554 logcat -d > "$DIAG_DIR/logcat_media_stuck_api${API_LEVEL}.txt" || true
         timeout 10s adb -s emulator-5554 shell pm list packages providers.media || true
         for pkg in com.google.android.providers.media.module com.android.providers.media.module; do
            timeout 10s adb -s emulator-5554 shell am force-stop "$pkg" || true
         done
         sleep 10
         timeout 10s adb -s emulator-5554 shell ls "$MO_DIR" | head -8 || true
         rescan_videos
      elif [ $((attempt % 5)) -eq 0 ]; then rescan_videos; fi
      sleep 3
   done
   cat "$DIAG_DIR/mediastore_api${API_LEVEL}.txt"
   echo "MediaStore scanned $VIDEO_ROWS test videos"
   if [ "$VIDEO_ROWS" -lt 7 ]; then echo "ERROR: test videos not scanned by MediaStore."; exit 1; fi

   if [ "$API_LEVEL" -ge 33 ]; then
      timeout 10s adb -s emulator-5554 shell pm grant tw.mediaorganizer android.permission.READ_MEDIA_VIDEO
      timeout 10s adb -s emulator-5554 shell pm grant tw.mediaorganizer android.permission.READ_MEDIA_IMAGES
   else
      timeout 10s adb -s emulator-5554 shell pm grant tw.mediaorganizer android.permission.READ_EXTERNAL_STORAGE
   fi
   timeout 10s adb -s emulator-5554 shell am force-stop tw.mediaorganizer || true
   timeout 10s adb -s emulator-5554 logcat -c || true
   timeout 30s adb -s emulator-5554 shell am start -W tw.mediaorganizer/.MainActivity
   sleep 8
   dump_ui window_dump_scan.xml
   tap_text "開始掃描" window_dump_scan.xml
   SCAN_DONE=false
   for attempt in $(seq 1 60); do
      sleep 5
      dump_ui window_dump_scan.xml || continue
      if grep -q "完成 ·" window_dump_scan.xml; then SCAN_DONE=true; break; fi
   done
   cp window_dump_scan.xml "$DIAG_DIR/window_dump_scan_done_api${API_LEVEL}.xml"
   timeout 10s adb -s emulator-5554 logcat -d -s MediaOrganizer > "$DIAG_DIR/video_prints_api${API_LEVEL}.txt" || true
   cat "$DIAG_DIR/video_prints_api${API_LEVEL}.txt"
   if [[ "$SCAN_DONE" != "true" ]]; then echo "ERROR: scan did not finish."; exit 1; fi
   if grep -qE "人物模型無法啟動|人物分析失敗" window_dump_scan.xml; then echo "ERROR: face model did not run."; exit 1; fi

   SUMMARY_GROUPS=$(grep -oP '\d+(?= 組影片共用片段)' window_dump_scan.xml | head -1 || true)
   echo "Shared-segment groups in summary: ${SUMMARY_GROUPS:-none}"
   for tab in 重複 相似 影片 人物 全部; do
      if ! grep -q "text=\"$tab\"" window_dump_scan.xml; then echo "ERROR: tab '$tab' not visible."; exit 1; fi
   done
   tap_text "影片" window_dump_scan.xml
   sleep 3
   : > window_dump_videos.xml
   for page in 1 2 3 4 5; do
      dump_ui window_dump_page.xml
      cat window_dump_page.xml >> window_dump_videos.xml
      cp window_dump_page.xml "$DIAG_DIR/window_dump_videos_p${page}_api${API_LEVEL}.xml"
      timeout 10s adb -s emulator-5554 shell screencap -p /sdcard/screen.png || true
      timeout 10s adb -s emulator-5554 pull /sdcard/screen.png "$DIAG_DIR/screen_videos_p${page}_api${API_LEVEL}.png" || true
      timeout 10s adb -s emulator-5554 shell input swipe 540 1500 540 700 400 || true
      sleep 2
   done
   SEG_GROUPS=${SUMMARY_GROUPS:-0}
   for name in mo_a_camera_like mo_b_reencoded_clip mo_c_hevc mo_d_compilation mo_f_rotated mo_g_mirrored; do
      if ! grep -q "$name" window_dump_videos.xml; then echo "ERROR: $name missing from video groups."; exit 1; fi
   done
   if grep -q "mo_e_unrelated" window_dump_videos.xml; then echo "ERROR: unrelated video was grouped."; exit 1; fi
   if [ "$SEG_GROUPS" -ne 2 ]; then echo "ERROR: expected 2 shared-segment groups."; exit 1; fi
   echo "PASS: video shared-segment groups found."
   # 直拍影片必須由系統解碼器取樣並轉正（不是靠備援方式碰巧對上）
   if ! grep "mo_f_rotated" "$DIAG_DIR/video_prints_api${API_LEVEL}.txt" | grep -q "rot=90"; then echo "ERROR: rotated video not decoded with rotation."; exit 1; fi
   if grep -q "retriever" "$DIAG_DIR/video_prints_api${API_LEVEL}.txt"; then echo "ERROR: decoder fell back to retriever."; exit 1; fi
   if ! grep -q "左右翻轉" window_dump_videos.xml; then echo "ERROR: mirrored video not labelled."; exit 1; fi
   # 只有完整包含在另一支裡的影片會標示：b、f 在 a 裡；合輯 d 只有一半相同，不可標示
   for name in mo_b_reencoded_clip mo_f_rotated; do
      if ! grep -oP "text=\"${name}[^\"]*" window_dump_videos.xml | grep -q "內容全在"; then echo "ERROR: $name not marked as contained."; exit 1; fi
   done
   for name in mo_a_camera_like mo_c_hevc mo_d_compilation mo_g_mirrored; do
      if grep -oP "text=\"${name}[^\"]*" window_dump_videos.xml | grep -q "內容全在"; then echo "ERROR: $name wrongly marked as contained."; exit 1; fi
   done
   echo "PASS: containment, rotation and mirror handled."

   # 兩組都按「選取整支重複的」（群組順序依媒體庫而定，每次都從清單頂端往下找）：總共只能勾到 b 和 f 兩支
   tap_group() {
      local title="$1"
      for attempt in 1 2 3 4 5 6; do
         timeout 10s adb -s emulator-5554 shell input swipe 540 750 540 1650 300 || true
         sleep 1
      done
      for attempt in $(seq 1 12); do
         dump_ui window_dump_page.xml
         # 只看這組標題之後的第一個按鈕
         grep -oP "text=\"共用片段的影片 · ${title}.*" window_dump_page.xml > window_dump_group.xml || true
         if grep -q 'text="選取整支重複的"' window_dump_group.xml; then
            sleep 1; tap_text "選取整支重複的" window_dump_group.xml; sleep 2; return 0
         fi
         timeout 10s adb -s emulator-5554 shell input swipe 540 1500 540 1050 800 || true
         sleep 2
      done
      echo "ERROR: group '$title' not reachable."; return 1
   }
   tap_group "4 支"
   dump_ui window_dump_page.xml
   if ! grep -q '已選 2 個' window_dump_page.xml; then echo "Tap may have been swallowed by scrolling; retrying once."; tap_group "4 支"; fi
   # 第二組只有部分相同：按了也不能多勾
   tap_group "2 支"
   dump_ui window_dump_page.xml
   cp window_dump_page.xml "$DIAG_DIR/window_dump_selected_api${API_LEVEL}.xml"
   timeout 10s adb -s emulator-5554 shell screencap -p /sdcard/screen.png || true
   timeout 10s adb -s emulator-5554 pull /sdcard/screen.png "$DIAG_DIR/screen_selected_api${API_LEVEL}.png" || true
   if ! grep -q '已選 2 個' window_dump_page.xml; then echo "ERROR: expected exactly 2 selected videos."; grep -oP 'text="已選[^"]*' window_dump_page.xml || true; exit 1; fi
   echo "PASS: only fully contained videos selected."

   # 重新啟動後再掃一次：全部沿用上次分析，結果相同
   timeout 10s adb -s emulator-5554 shell am force-stop tw.mediaorganizer || true
   timeout 10s adb -s emulator-5554 logcat -c || true
   timeout 30s adb -s emulator-5554 shell am start -W tw.mediaorganizer/.MainActivity
   sleep 6
   dump_ui window_dump_rescan.xml
   tap_text "開始掃描" window_dump_rescan.xml
   RESCAN_DONE=false
   for attempt in $(seq 1 20); do
      sleep 3
      dump_ui window_dump_rescan.xml || continue
      if grep -q "完成 ·" window_dump_rescan.xml; then RESCAN_DONE=true; break; fi
   done
   cp window_dump_rescan.xml "$DIAG_DIR/window_dump_rescan_api${API_LEVEL}.xml"
   if [[ "$RESCAN_DONE" != "true" ]]; then echo "ERROR: second scan did not finish."; exit 1; fi
   timeout 10s adb -s emulator-5554 logcat -d -s MediaOrganizer > "$DIAG_DIR/rescan_api${API_LEVEL}.txt" || true
   # 測試途中覆寫的截圖本來就該重新分析；影片沒變，不可再取樣
   if ! grep -q "影片 0 支取樣" "$DIAG_DIR/rescan_api${API_LEVEL}.txt" || ! grep -qP "沿用上次分析 [7-9] 個" window_dump_rescan.xml; then echo "ERROR: second scan did not reuse analysis."; cat "$DIAG_DIR/rescan_api${API_LEVEL}.txt"; exit 1; fi
   if ! grep -q "2 組影片共用片段" window_dump_rescan.xml; then echo "ERROR: second scan gave different groups."; exit 1; fi
   echo "PASS: second scan reused cached analysis."

   # 設定 → 複製診斷記錄
   dump_ui window_dump_main.xml
   BOUNDS=$(grep -oP 'resource-id="tw.mediaorganizer:id/btn_settings".*?bounds="\K[^"]+' window_dump_main.xml || echo "")
   if [ -z "$BOUNDS" ]; then echo "ERROR: Settings button not found for log copy."; exit 1; fi
   X1=$(echo $BOUNDS | grep -oP '^\[\K\d+'); Y1=$(echo $BOUNDS | grep -oP '^\[\d+,\K\d+')
   X2=$(echo $BOUNDS | grep -oP '\]\[\K\d+'); Y2=$(echo $BOUNDS | grep -oP '\]\[\d+,\K\d+')
   timeout 10s adb -s emulator-5554 shell input tap $(( (X1 + X2) / 2 )) $(( (Y1 + Y2) / 2 ))
   sleep 3
   FOUND_COPY=false
   for attempt in 1 2 3 4 5 6; do
      dump_ui window_dump_log.xml || true
      if grep -q 'text="複製診斷記錄"' window_dump_log.xml; then FOUND_COPY=true; break; fi
      timeout 10s adb -s emulator-5554 shell input swipe 540 1600 540 500 400 || true
      sleep 1
   done
   cp window_dump_log.xml "$DIAG_DIR/window_dump_log_api${API_LEVEL}.xml"
   if [[ "$FOUND_COPY" != "true" ]]; then echo "ERROR: copy-log button not found in settings."; exit 1; fi
   tap_text "複製診斷記錄" window_dump_log.xml
   sleep 2
   timeout 10s adb -s emulator-5554 shell screencap -p /sdcard/screen.png || true
   timeout 10s adb -s emulator-5554 pull /sdcard/screen.png "$DIAG_DIR/screen_log_copied_api${API_LEVEL}.png" || true
   if ! timeout 10s adb -s emulator-5554 shell pidof tw.mediaorganizer >/dev/null; then echo "ERROR: app died after copying log."; exit 1; fi
   timeout 10s adb -s emulator-5554 logcat -d -s MediaOrganizer > "$DIAG_DIR/diaglog_api${API_LEVEL}.txt" || true
   grep -q "掃描完成" "$DIAG_DIR/diaglog_api${API_LEVEL}.txt" || { echo "ERROR: diagnostic log missing scan summary."; exit 1; }
   echo "PASS: diagnostic log copied."

   # 真的刪除兩支影片（進系統垃圾桶），再從設定還原
   video_visible() {
      timeout 10s adb -s emulator-5554 shell content query --uri content://media/external/video/media --projection _display_name > window_dump_rows.txt 2>&1 || true
      grep -cE "_display_name=(mo_b_reencoded_clip|mo_f_rotated)" window_dump_rows.txt || true
   }
   wait_text() {
      local pattern="$1" xml="$2"
      for attempt in 1 2 3 4 5 6 7 8 9 10; do
         dump_ui "$xml" || true
         if grep -qE "$pattern" "$xml"; then return 0; fi
         sleep 2
      done
      cp "$xml" "$DIAG_DIR/window_dump_wait_failed_api${API_LEVEL}.xml"
      echo "ERROR: '$pattern' did not appear."; return 1
   }
   timeout 10s adb -s emulator-5554 shell input keyevent 4
   sleep 2
   dump_ui window_dump_page.xml
   tap_text "影片" window_dump_page.xml
   sleep 2
   tap_group "4 支"
   dump_ui window_dump_page.xml
   if ! grep -q '已選 2 個' window_dump_page.xml; then tap_group "4 支"; fi
   wait_text '已選 2 個' window_dump_page.xml
   [ "$(video_visible)" -eq 2 ] || { echo "ERROR: videos missing before deletion."; exit 1; }
   tap_text "刪除所選檔" window_dump_page.xml
   wait_text 'text="(Allow|ALLOW)"' window_dump_allow.xml
   cp window_dump_allow.xml "$DIAG_DIR/window_dump_trash_api${API_LEVEL}.xml"
   tap_text "(?i:allow)" window_dump_allow.xml
   wait_text '已移到垃圾桶 2 個' window_dump_deleted.xml
   if grep -q '失敗' window_dump_deleted.xml; then echo "ERROR: deletion reported failures."; exit 1; fi
   timeout 10s adb -s emulator-5554 shell screencap -p /sdcard/screen.png || true
   timeout 10s adb -s emulator-5554 pull /sdcard/screen.png "$DIAG_DIR/screen_deleted_api${API_LEVEL}.png" || true
   [ "$(video_visible)" -eq 0 ] || { echo "ERROR: videos still listed after deletion."; exit 1; }
   echo "PASS: two videos moved to the system trash."

   timeout 10s adb -s emulator-5554 shell input tap $(( (X1 + X2) / 2 )) $(( (Y1 + Y2) / 2 ))
   sleep 3
   FOUND_RESTORE=false
   for attempt in 1 2 3 4 5 6; do
      dump_ui window_dump_restore.xml || true
      if grep -q 'text="還原最近刪除"' window_dump_restore.xml; then FOUND_RESTORE=true; break; fi
      timeout 10s adb -s emulator-5554 shell input swipe 540 1600 540 900 400 || true
      sleep 1
   done
   if [[ "$FOUND_RESTORE" != "true" ]]; then echo "ERROR: restore button not found."; exit 1; fi
   tap_text "還原最近刪除" window_dump_restore.xml
   wait_text '最近一次刪除的 2 個檔案' window_dump_restore.xml
   tap_text "還原" window_dump_restore.xml
   wait_text 'text="(Allow|ALLOW)"' window_dump_allow.xml
   tap_text "(?i:allow)" window_dump_allow.xml
   RESTORED=0
   for attempt in 1 2 3 4 5 6 7 8 9 10; do
      sleep 2; RESTORED=$(video_visible); [ "$RESTORED" -eq 2 ] && break
   done
   [ "$RESTORED" -eq 2 ] || { echo "ERROR: videos not restored."; exit 1; }
   timeout 10s adb -s emulator-5554 shell input keyevent 4
   wait_text '已還原 2 個' window_dump_restored.xml
   echo "PASS: deleted videos restored."
   no_crash() {
      timeout 20s adb -s emulator-5554 logcat -d > window_dump_logcat.txt || true
      if grep -A6 "FATAL EXCEPTION" window_dump_logcat.txt; then echo "ERROR: app crashed."; exit 1; fi
   }
   no_crash

   app_log() { timeout 20s adb -s emulator-5554 logcat -d -s MediaOrganizer > "$DIAG_DIR/$1_api${API_LEVEL}.txt" || true; }
   wait_log() {
      local pattern="$1" name="$2" tries="$3"
      for attempt in $(seq 1 "$tries"); do
         app_log "$name"
         if grep -q "$pattern" "$DIAG_DIR/${name}_api${API_LEVEL}.txt"; then return 0; fi
         sleep 2
      done
      echo "ERROR: log '$pattern' did not appear."; tail -20 "$DIAG_DIR/${name}_api${API_LEVEL}.txt"; return 1
   }
   # ---- 真的移動兩支影片，再從設定復原 ----
   video_paths() {
      timeout 10s adb -s emulator-5554 shell content query --uri content://media/external/video/media --projection _display_name:relative_path > window_dump_rows.txt 2>&1 || true
      grep -E "_display_name=(mo_b_reencoded_clip|mo_f_rotated_portrait)\.mp4," window_dump_rows.txt | grep -c "relative_path=$1" || true
   }
   wait_paths() {
      for attempt in 1 2 3 4 5 6 7 8 9 10; do
         [ "$(video_paths "$1")" -eq 2 ] && return 0
         sleep 2
      done
      cat window_dump_rows.txt; echo "ERROR: videos are not in $1."; return 1
   }
   timeout 10s adb -s emulator-5554 logcat -c || true
   wait_text 'text="開始掃描"' window_dump_page.xml
   tap_text "開始掃描" window_dump_page.xml
   wait_log "掃描完成" move_scan 60
   sleep 2
   dump_ui window_dump_page.xml
   tap_text "影片" window_dump_page.xml
   sleep 2
   tap_group "4 支"
   dump_ui window_dump_page.xml
   if ! grep -q '已選 2 個' window_dump_page.xml; then tap_group "4 支"; fi
   wait_text '已選 2 個' window_dump_page.xml
   wait_paths "Movies/mo_smoke/"
   tap_text "移到此資料夾" window_dump_page.xml
   wait_text '選擇移入的目的資料夾' window_dump_move.xml
   tap_text "\[ 新增/手動輸入資料夾… \]" window_dump_move.xml
   wait_text '輸入目的資料夾名稱' window_dump_move.xml
   tap_text "確定" window_dump_move.xml
   wait_text 'text="移動"' window_dump_move.xml
   grep -q '確認移動 2 個檔案' window_dump_move.xml || { echo "ERROR: unexpected move confirmation."; exit 1; }
   tap_text "移動" window_dump_move.xml
   wait_text 'text="(Allow|ALLOW)"' window_dump_allow.xml
   tap_text "(?i:allow)" window_dump_allow.xml
   wait_text '移動完成 · 成功 2 · 失敗 0' window_dump_moved.xml
   wait_paths "DCIM/整理收藏/"
   echo "PASS: two videos moved to another folder."
   timeout 10s adb -s emulator-5554 shell input tap $(( (X1 + X2) / 2 )) $(( (Y1 + Y2) / 2 ))
   sleep 3
   for attempt in 1 2 3 4 5 6; do
      dump_ui window_dump_undo.xml || true
      if grep -q 'text="復原上次移動"' window_dump_undo.xml; then break; fi
      timeout 10s adb -s emulator-5554 shell input swipe 540 1600 540 900 400 || true
      sleep 1
   done
   tap_text "復原上次移動" window_dump_undo.xml
   wait_text '將 2 個檔案移回原資料夾' window_dump_undo.xml
   tap_text "復原" window_dump_undo.xml
   wait_text 'text="(Allow|ALLOW)"' window_dump_allow.xml
   tap_text "(?i:allow)" window_dump_allow.xml
   wait_paths "Movies/mo_smoke/"
   timeout 10s adb -s emulator-5554 shell input keyevent 4
   wait_text '復原完成 · 成功 2 · 失敗 0' window_dump_undo.xml
   echo "PASS: moved videos returned to the original folder."
   no_crash

   # ---- 多張照片同時分析；改「相似程度」後重掃不必重新分析；背景掃描 ----
   media_rows() { timeout 10s adb -s emulator-5554 shell content query --uri "content://media/external/$1/media" --projection _display_name:_size 2>/dev/null | grep "$2" | grep -cE "_size=[1-9]" || true; }
   # 舊版系統只登記新放入的檔案：重掃整個儲存空間會和 Google Play 服務的索引互鎖，媒體庫好幾分鐘都不能用
   register_media() {
      if [ "$API_LEVEL" -ge 33 ]; then
         timeout 30s adb -s emulator-5554 shell content call --uri content://media --method scan_volume --arg external_primary >/dev/null 2>&1 || true
      else
         timeout 150s adb -s emulator-5554 shell "for f in $1; do am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file://\$f; done" >/dev/null 2>&1 || true
      fi
   }
   wait_media() {
      local kind="$1" prefix="$2" want="$3" files="$4" rows=0
      for attempt in $(seq 1 40); do
         rows=$(media_rows "$kind" "$prefix"); [ "$rows" -ge "$want" ] && return 0
         if [ $((attempt % 15)) -eq 3 ]; then register_media "$files"; fi
         sleep 2
      done
      echo "ERROR: only $rows of $want '$prefix' files listed."; return 1
   }
   open_settings() {
      timeout 10s adb -s emulator-5554 shell input tap $(( (X1 + X2) / 2 )) $(( (Y1 + Y2) / 2 ))
      wait_text '相似程度' window_dump_opts.xml
   }
   PHOTOS=40
   rm -rf dist/test-photos; mkdir -p dist/test-photos
   python3 tests/make-photos.py dist/test-photos "$PHOTOS"
   timeout 120s adb -s emulator-5554 push dist/test-photos /data/local/tmp/ >/dev/null
   timeout 10s adb -s emulator-5554 shell mkdir -p /storage/emulated/0/Pictures/mo_smoke
   timeout 120s adb -s emulator-5554 shell "cp /data/local/tmp/test-photos/*.png /storage/emulated/0/Pictures/mo_smoke/"
   wait_media images mo_photo_ "$PHOTOS" "/storage/emulated/0/Pictures/mo_smoke/*.png"

   timeout 10s adb -s emulator-5554 logcat -c || true
   wait_text 'text="開始掃描"' window_dump_page.xml
   tap_text "開始掃描" window_dump_page.xml
   wait_log "掃描完成" photos 60
   PHOTO_LINE=$(grep "分析完成" "$DIAG_DIR/photos_api${API_LEVEL}.txt"); echo "$PHOTO_LINE"
   echo "$PHOTO_LINE" | grep -qP "同時 [2-4] 張" || { echo "ERROR: photos not analysed in parallel."; exit 1; }
   echo "$PHOTO_LINE" | grep -q "讀取失敗 0" || { echo "ERROR: some files could not be read."; exit 1; }
   echo "PASS: photos analysed in parallel."

   timeout 10s adb -s emulator-5554 logcat -c || true
   open_settings
   for attempt in 1 2 3; do timeout 10s adb -s emulator-5554 shell input swipe 1060 500 1060 1600 300 || true; sleep 1; done
   wait_text 'text="選擇來源資料夾"' window_dump_opts.xml
   tap_text "選擇來源資料夾" window_dump_opts.xml
   wait_text 'text="Movies/mo_smoke"' window_dump_folders.xml
   grep -q 'text="Pictures/mo_smoke"' window_dump_folders.xml || { echo "ERROR: photo folder missing from the list."; exit 1; }
   tap_text "取消" window_dump_folders.xml
   echo "PASS: folder list loaded."
   wait_text 'text="嚴格（建議）"' window_dump_opts.xml
   tap_text "嚴格（建議）" window_dump_opts.xml
   wait_text 'text="一般"' window_dump_opts.xml
   tap_text "一般" window_dump_opts.xml
   sleep 2
   timeout 10s adb -s emulator-5554 shell input keyevent 4
   wait_text 'text="開始掃描"' window_dump_page.xml
   tap_text "開始掃描" window_dump_page.xml
   wait_log "掃描完成" strictness 60
   grep "掃描開始\|分析完成" "$DIAG_DIR/strictness_api${API_LEVEL}.txt"
   grep -q "人物=true 相似度位元=8" "$DIAG_DIR/strictness_api${API_LEVEL}.txt" || { echo "ERROR: strictness was not changed."; exit 1; }
   REUSED=$(grep -oP "沿用 \K\d+(?= 個)" "$DIAG_DIR/strictness_api${API_LEVEL}.txt" | tail -1)
   # 螢幕截圖檔可能在兩次掃描之間被測試覆寫；其餘 40 張照片和 7 支影片都要沿用
   [ "${REUSED:-0}" -ge $((PHOTOS + 7)) ] || { echo "ERROR: changing strictness re-analysed files (reused ${REUSED:-0})."; exit 1; }
   echo "PASS: changing strictness reuses all analysis."

   # 重新啟動：背景載入上次結果後，畫面要顯示記錄並能開始掃描
   timeout 10s adb -s emulator-5554 shell am force-stop tw.mediaorganizer
   timeout 10s adb -s emulator-5554 logcat -c || true
   timeout 30s adb -s emulator-5554 shell am start -W tw.mediaorganizer/.MainActivity
   wait_log "載入上次記錄" relaunch 15
   wait_text '已載入上次記錄' window_dump_page.xml
   grep -q '共用片段的影片\|組影片共用片段' window_dump_page.xml || { echo "ERROR: last result not shown."; exit 1; }
   grep "載入上次記錄" "$DIAG_DIR/relaunch_api${API_LEVEL}.txt"
   echo "PASS: last result restored after relaunch."
   # 上面選過「一般」，重開後要還在
   open_settings
   grep -q 'text="一般"' window_dump_opts.xml || { echo "ERROR: similarity setting was not remembered."; exit 1; }
   timeout 10s adb -s emulator-5554 shell input keyevent 4
   wait_text 'text="開始掃描"' window_dump_page.xml
   echo "PASS: settings remembered after relaunch."

   # ---- 掃描後從外部刪掉要保留的那份：不可以再刪掉最後一份 ----
   PHOTO_DIR=/storage/emulated/0/Pictures/mo_smoke
   SIMILAR_BEFORE=$(grep "掃描完成" "$DIAG_DIR/strictness_api${API_LEVEL}.txt" | grep -oP '相似 \K\d+' | tail -1)
   wait_gone() {
      for attempt in 1 2 3 4 5 6 7 8 9 10; do
         [ "$(media_rows images "$1")" -eq 0 ] && return 0
         sleep 2
      done
      echo "ERROR: $1 is still listed after being deleted outside the app."; return 1
   }
   # $1 要留在分組裡被勾選的複本；其餘那份是先前就有的
   tick_copy() {
      timeout 10s adb -s emulator-5554 logcat -c || true
      wait_text 'text="開始掃描"' window_dump_page.xml
      tap_text "開始掃描" window_dump_page.xml
      wait_log "掃描完成" "$1" 60
      grep "掃描完成" "$DIAG_DIR/$1_api${API_LEVEL}.txt"
      grep "掃描完成" "$DIAG_DIR/$1_api${API_LEVEL}.txt" | grep -q "重複 1 相似 ${SIMILAR_BEFORE} " || { echo "ERROR: identical copies must be listed once, under duplicates only."; exit 1; }
      sleep 2
      dump_ui window_dump_page.xml
      tap_text "重複" window_dump_page.xml
      wait_text 'text="選取其餘項目"' window_dump_page.xml
      tap_text "選取其餘項目" window_dump_page.xml
      wait_text '已選 1 個' window_dump_page.xml
   }
   timeout 10s adb -s emulator-5554 shell cp "$PHOTO_DIR/mo_photo_00.png" "$PHOTO_DIR/mo_dup_a.png"
   wait_media images mo_dup_a 1 "$PHOTO_DIR/mo_dup_a.png"
   tick_copy dup_a
   timeout 10s adb -s emulator-5554 shell rm "$PHOTO_DIR/mo_photo_00.png"
   wait_gone mo_photo_00
   dump_ui window_dump_page.xml
   tap_text "刪除所選檔" window_dump_page.xml
   wait_text '已取消勾選 1 個' window_dump_outdated.xml
   cp window_dump_outdated.xml "$DIAG_DIR/window_dump_outdated_api${API_LEVEL}.xml"
   if grep -qE 'text="(Allow|ALLOW)"' window_dump_outdated.xml; then echo "ERROR: deletion went ahead."; exit 1; fi
   [ "$(media_rows images mo_dup_a)" -eq 1 ] || { echo "ERROR: last copy was deleted."; exit 1; }
   echo "PASS: last copy is kept when the other one was deleted outside the app."

   timeout 10s adb -s emulator-5554 shell cp "$PHOTO_DIR/mo_dup_a.png" "$PHOTO_DIR/mo_dup_b.png"
   wait_media images mo_dup_b 1 "$PHOTO_DIR/mo_dup_b.png"
   tick_copy dup_b
   timeout 10s adb -s emulator-5554 shell input keyevent 3
   timeout 10s adb -s emulator-5554 shell rm "$PHOTO_DIR/mo_dup_a.png"
   wait_gone mo_dup_a
   timeout 30s adb -s emulator-5554 shell am start -W tw.mediaorganizer/.MainActivity
   wait_text '已取消勾選 1 個' window_dump_outdated.xml
   if grep -q 'text="刪除所選檔"' window_dump_outdated.xml; then echo "ERROR: last copy is still ticked."; exit 1; fi
   echo "PASS: returning to the app refreshes outdated groups."
   no_crash

   # 背景掃描：影片複製成很多份，讓掃描夠久
   COPIES=60
   timeout 120s adb -s emulator-5554 shell "for i in \$(seq 1 $COPIES); do cp $MO_DIR/mo_d_compilation.mp4 $MO_DIR/bg_copy_\$i.mp4; done"
   wait_media video bg_copy_ "$COPIES" "$MO_DIR/bg_copy_*.mp4"
   if [ "$API_LEVEL" -ge 33 ]; then timeout 10s adb -s emulator-5554 shell pm grant tw.mediaorganizer android.permission.POST_NOTIFICATIONS; fi
   if [ "$API_LEVEL" -ge 35 ]; then
      # 把系統的背景時限從 6 小時縮成 5 秒
      timeout 10s adb -s emulator-5554 shell device_config set_sync_disabled_for_tests persistent || true
      timeout 10s adb -s emulator-5554 shell device_config put activity_manager data_sync_fgs_timeout_duration 5000
   fi
   open_settings
   # 設定頁會記住上次捲到的位置
   for attempt in 1 2 3; do timeout 10s adb -s emulator-5554 shell input swipe 1060 500 1060 1600 300 || true; sleep 1; done
   wait_text 'text="鎖屏後繼續掃描"' window_dump_opts.xml
   tap_text "鎖屏後繼續掃描" window_dump_opts.xml
   sleep 1
   timeout 10s adb -s emulator-5554 shell input keyevent 4
   wait_text 'text="開始掃描"' window_dump_page.xml
   timeout 10s adb -s emulator-5554 logcat -c || true
   BG_PID=$(timeout 10s adb -s emulator-5554 shell pidof tw.mediaorganizer | tr -d '\r\n')
   tap_text "開始掃描" window_dump_page.xml
   sleep 2
   timeout 10s adb -s emulator-5554 shell dumpsys activity services tw.mediaorganizer > "$DIAG_DIR/service_running_api${API_LEVEL}.txt" || true
   grep -q "isForeground=true" "$DIAG_DIR/service_running_api${API_LEVEL}.txt" || { echo "ERROR: background scan service not in foreground state."; exit 1; }
   timeout 10s adb -s emulator-5554 shell input keyevent 3
   if [ "$API_LEVEL" -ge 35 ]; then
      wait_log "背景掃描已達系統時限" background 30
      # 沒有及時停止的話，系統約 10 秒後會讓程式閃退
      sleep 20
   else
      wait_log "掃描完成" background 90
      sleep 5
   fi
   app_log background; tail -4 "$DIAG_DIR/background_api${API_LEVEL}.txt"
   no_crash
   [ "$(timeout 10s adb -s emulator-5554 shell pidof tw.mediaorganizer | tr -d '\r\n')" = "$BG_PID" ] || { echo "ERROR: app was killed during the background scan."; exit 1; }
   timeout 10s adb -s emulator-5554 shell dumpsys activity services tw.mediaorganizer > "$DIAG_DIR/service_stopped_api${API_LEVEL}.txt" || true
   if grep -q "isForeground=true" "$DIAG_DIR/service_stopped_api${API_LEVEL}.txt"; then echo "ERROR: service still running."; exit 1; fi
   timeout 10s adb -s emulator-5554 shell dumpsys notification --noredact > window_dump_notifications.txt || true
   if grep -q "NotificationRecord.*tw.mediaorganizer" window_dump_notifications.txt; then echo "ERROR: scan notification left behind."; exit 1; fi
   timeout 30s adb -s emulator-5554 shell am start -W tw.mediaorganizer/.MainActivity
   if [ "$API_LEVEL" -ge 35 ]; then
      wait_text '已達系統允許的背景執行時間' window_dump_page.xml
      timeout 10s adb -s emulator-5554 logcat -c || true
      tap_text "開始掃描" window_dump_page.xml
      wait_log "掃描完成" resumed 90
      grep "分析完成" "$DIAG_DIR/resumed_api${API_LEVEL}.txt"
      REUSED=$(grep -oP "沿用 \K\d+(?= 個)" "$DIAG_DIR/resumed_api${API_LEVEL}.txt" | tail -1)
      [ "${REUSED:-0}" -gt $((PHOTOS + 7)) ] || { echo "ERROR: work done before the time limit was lost."; exit 1; }
      echo "PASS: system time limit stops the scan cleanly and the next scan resumes."
   else
      wait_text '完成 ·' window_dump_page.xml
      echo "PASS: background scan finishes and stops its service."
   fi
   no_crash

   # ---- 清除快取要先確認：取消時結果還在，確定後才清除 ----
   ask_clear() {
      open_settings
      for attempt in 1 2 3 4 5 6; do
         dump_ui window_dump_clear.xml || true
         if grep -q 'text="清除縮圖與分析快取"' window_dump_clear.xml; then break; fi
         timeout 10s adb -s emulator-5554 shell input swipe 540 1600 540 900 400 || true
         sleep 1
      done
      tap_text "清除縮圖與分析快取" window_dump_clear.xml
      wait_text 'text="清除縮圖與分析快取？"' window_dump_clear.xml
   }
   ask_clear
   tap_text "取消" window_dump_clear.xml
   sleep 1
   timeout 10s adb -s emulator-5554 shell input keyevent 4
   wait_text '完成 ·' window_dump_page.xml
   if grep -q '快取已清除' window_dump_page.xml; then echo "ERROR: cache cleared without confirmation."; exit 1; fi
   ask_clear
   tap_text "清除" window_dump_clear.xml
   sleep 1
   timeout 10s adb -s emulator-5554 shell input keyevent 4
   wait_text '快取已清除' window_dump_page.xml
   echo "PASS: clearing the cache asks first."
   no_crash
fi

if [[ "$CRASH_FOUND" == "true" ]]; then
   echo "Smoke test failed."
   exit 1
else
   echo "Smoke test passed."
fi
