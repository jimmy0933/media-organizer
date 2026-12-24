# 影片共用片段測試素材

模擬器冒煙測試（`tests/emulator-smoke.sh`）推到模擬器上掃描，驗證「影片」分頁的共用片段比對。

| 檔案 | 內容 | 編碼 |
|---|---|---|
| `mo_a_camera_like.mp4` | Elephants Dream 200–240 秒 | H.264 426×240，每秒一個關鍵影格（類似手機錄影） |
| `mo_b_reencoded_clip.mp4` | Elephants Dream 225–237 秒 | H.264 640×360 30fps，只有 2 個關鍵影格 |
| `mo_c_hevc.mp4` | Sintel 100–130 秒 | HEVC 640×272，關鍵影格稀疏 |
| `mo_d_compilation.mp4` | Sintel 300–310 秒 + 115–125 秒 | H.264 合輯 |
| `mo_e_unrelated.mp4` | Elephants Dream 500–520 秒 | H.264，不和其他檔案共用內容 |
| `mo_f_rotated_portrait.mp4` | a 的 2–12 秒，躺著存放、以旋轉標記轉正 | H.264 360×640，rotation 90 |
| `mo_g_mirrored.mp4` | a 的 3–12 秒，左右翻轉 | H.264 |

預期結果：兩組共用片段，{a, b, f, g} 與 {c, d}；b、f 整支包含在 a 裡；e 不在任何一組。

素材來源（皆為 Blender Foundation 開放影片，依 Creative Commons 姓名標示授權使用）：

- *Elephants Dream* © 2006 Blender Foundation / Netherlands Media Art Institute, CC BY 2.5, https://orange.blender.org
- *Sintel* © 2010 Blender Foundation, CC BY 3.0, https://durian.blender.org
