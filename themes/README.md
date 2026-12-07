# Antigravity Android Custom Themes (`AGY-Themes`)

พอร์ตและปรับแต่งสำหรับ **Antigravity Android** (ต่อยอดจาก `killgame1234/antigravity-themes-unofficial` ภายใต้ **MIT License** ดูรายละเอียดใน `LICENSE`)

## โครงสร้างโฟลเดอร์ธีมบนเครื่อง
วางธีมไว้ที่:
`/storage/emulated/0/Documents/AGY-Themes/<ThemeId>/`

- `theme.json` — เมตาดาต้าธีม (`name`, `author`, `version`, `allowScript`, `backgroundVideo`, `backgroundVideoPoster`, `backgroundVideoOpacity`)
- `theme.css` — สไตล์ CSS (รองรับตัวแปร `--background`, `--card`, `--sidebar`, `--border` และ `url('./assets/...')`)
- `assets/` — รูปภาพ (`.webp`/`.png`/`.svg`), ฟอนต์ (`.woff2`), และวิดีโอพื้นหลังอนิเมะ (`.mp4`/`.webm`)

## ความปลอดภัย
- ค่าเริ่มต้น `allowScript` คือ `false` (ฉีดเฉพาะ CSS ที่ผ่านการกรอง + แสดงวิดีโอพื้นหลังแบบ declarative `<video>` โดยไม่รัน JS)
- ธีมไม่สามารถเข้าถึง `window.Android` หรือ native bridge (`exec`, `shizuku`, `saveBlob`) ได้
