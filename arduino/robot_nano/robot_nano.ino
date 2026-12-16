// Robi - firmware Arduino Nano
// Penghubung: HP (USB OTG) <-> Nano <-> driver motor L298N <-> 2 motor RC
//
// Protokol serial 115200 baud, tiap perintah diakhiri newline:
//   M <kiri> <kanan>   kecepatan -255..255 per motor (negatif = mundur)
//   S                  berhenti
//   P                  ping -> dibalas "OK"
// Balasan berkala (jika sonar aktif): "D <cm>"
//
// Keamanan:
//   - Watchdog: motor berhenti sendiri jika 500 ms tidak ada perintah
//   - Sonar HC-SR04: tidak boleh maju jika ada penghalang < 12 cm

#define USE_SONAR 1   // ubah ke 0 jika belum memasang HC-SR04

// Motor kiri (OUT1/OUT2 L298N)
const uint8_t ENA = 5;   // PWM
const uint8_t IN1 = 7;
const uint8_t IN2 = 8;
// Motor kanan (OUT3/OUT4 L298N)
const uint8_t ENB = 6;   // PWM
const uint8_t IN3 = 9;
const uint8_t IN4 = 10;
// Sonar
const uint8_t TRIG = 11;
const uint8_t ECHO = 12;

const unsigned long WATCHDOG_MS = 500;
const unsigned long SONAR_MS = 120;
const int STOP_CM = 12;

unsigned long lastCmd = 0;
unsigned long lastSonar = 0;
int curL = 0, curR = 0;
int distanceCm = 999;
char buf[24];
uint8_t len = 0;

void setMotor(uint8_t en, uint8_t a, uint8_t b, int v) {
  v = constrain(v, -255, 255);
  if (v > 0)      { digitalWrite(a, HIGH); digitalWrite(b, LOW); }
  else if (v < 0) { digitalWrite(a, LOW);  digitalWrite(b, HIGH); }
  else            { digitalWrite(a, LOW);  digitalWrite(b, LOW); }
  analogWrite(en, abs(v));
}

void drive(int l, int r) {
  curL = l;
  curR = r;
#if USE_SONAR
  if (distanceCm < STOP_CM && l > 0 && r > 0) { l = 0; r = 0; }
#endif
  setMotor(ENA, IN1, IN2, l);
  setMotor(ENB, IN3, IN4, r);
}

#if USE_SONAR
int readSonar() {
  digitalWrite(TRIG, LOW);
  delayMicroseconds(2);
  digitalWrite(TRIG, HIGH);
  delayMicroseconds(10);
  digitalWrite(TRIG, LOW);
  unsigned long d = pulseIn(ECHO, HIGH, 25000UL);
  if (d == 0) return 999;
  return (int)(d / 58UL);
}
#endif

void handleLine() {
  if (buf[0] == 'M') {
    int l = 0, r = 0;
    if (sscanf(buf, "M %d %d", &l, &r) == 2) {
      lastCmd = millis();
      drive(l, r);
    }
  } else if (buf[0] == 'S') {
    lastCmd = millis();
    drive(0, 0);
  } else if (buf[0] == 'P') {
    Serial.println(F("OK"));
  }
}

void setup() {
  pinMode(ENA, OUTPUT); pinMode(IN1, OUTPUT); pinMode(IN2, OUTPUT);
  pinMode(ENB, OUTPUT); pinMode(IN3, OUTPUT); pinMode(IN4, OUTPUT);
#if USE_SONAR
  pinMode(TRIG, OUTPUT);
  pinMode(ECHO, INPUT);
#endif
  drive(0, 0);
  Serial.begin(115200);
}

void loop() {
  while (Serial.available()) {
    char c = Serial.read();
    if (c == '\n' || c == '\r') {
      if (len > 0) { buf[len] = 0; handleLine(); len = 0; }
    } else if (len < sizeof(buf) - 1) {
      buf[len++] = c;
    } else {
      len = 0;  // baris terlalu panjang, buang
    }
  }

  unsigned long now = millis();

  if ((curL != 0 || curR != 0) && now - lastCmd > WATCHDOG_MS) {
    drive(0, 0);
  }

#if USE_SONAR
  if (now - lastSonar >= SONAR_MS) {
    lastSonar = now;
    distanceCm = readSonar();
    Serial.print(F("D "));
    Serial.println(distanceCm);
    drive(curL, curR);  // terapkan ulang agar batas sonar langsung berlaku
  }
#endif
}
