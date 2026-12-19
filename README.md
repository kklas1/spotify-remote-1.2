# Spotify Remote (Fabric, MC 1.21.1)

U = เปิด/ปิดแผงกระจกใส (pop animation, อยู่ด้านบนจอ, ไม่เบลอเกม)
\  = เล่น/หยุด   ]  = ถัดไป   [  = ก่อนหน้า

## เปิดใช้ปก / คิว / ค้นหาเพลง (ต้อง Spotify Premium)
1. developer.spotify.com/dashboard -> Create app
2. Redirect URI: http://127.0.0.1:8888/callback  (Web API)
3. คัดลอก Client ID ไปใส่ใน .minecraft/config/spotifyremote.json  {"clientId": "..."}
4. รีสตาร์ทเกม -> กด U -> กด Connect -> ล็อกอินในเบราว์เซอร์
ถ้าไม่ Connect ปุ่ม prev/play/next ยังใช้ได้ผ่านปุ่ม Media ของระบบ
