# Server sinyal Robi (opsional)
Dipakai jika server awan gratis PeerJS bermasalah. Di aplikasi: Pengaturan > Host = alamat server ini.
- Lokal / Tailscale: `npm install && npm start`, Host = IP PC, Port 9000, TLS mati.
- Hosting gratis (mis. Render): Web Service dari folder `server`, Build `npm install`, Start `npm start`. Host = `nama-app.onrender.com`, Port 443, TLS aktif.
