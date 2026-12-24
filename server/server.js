// Server sinyal PeerJS milik sendiri. Jalankan: npm install && npm start
const { PeerServer } = require('peer');
const port = process.env.PORT || 9000;
PeerServer({ port, path: '/', host: '0.0.0.0', proxied: true });
console.log('Server sinyal Robi aktif di port ' + port);
