#!/bin/bash
# Abre o app num celular virtual (GitHub Actions) e fotografa as telas, para avaliar o visual de verdade.
P=com.motorota; S=/tmp/telas; mkdir -p $S
LON=-43.3117; LAT=-22.7858   # centro de Duque de Caxias
sh() { adb shell "$@"; }
dump() { sh uiautomator dump /sdcard/u.xml >/dev/null 2>&1; sh cat /sdcard/u.xml; }
foto() { sleep "${2:-1}"; adb exec-out screencap -p > "$S/$1.png"; echo "foto $1"; }
t() { # toca no texto/descricao que comeca com $1
  for _ in 1 2 3 4 5; do
    b=$(dump | grep -oE "(text|content-desc)=\"$1[^\"]*\"[^>]*bounds=\"[^\"]*\"" | head -1 | grep -oE 'bounds="[^"]*"' | grep -oE '[0-9]+' | tr '\n' ' ')
    [ -n "$b" ] && break; sleep 2
  done
  [ -z "$b" ] && { echo "NAO ACHEI: $1"; return 1; }
  set -- $b; sh input tap $(( ($1+$3)/2 )) $(( ($2+$4)/2 )); }
reabre() { sh am force-stop $P; sh am start -n $P/.MainActivity >/dev/null; for _ in 1 2 3; do sleep 2; gps $LON $LAT; done; }
zoom() { for _ in $(seq 1 $1); do sh "cmd input tap 540 1150; sleep 0.06; cmd input tap 540 1150"; sleep 2; done; }
gps() { adb emu geo fix $1 $2 >/dev/null; }

sleep 45 # deixa o celular virtual terminar de ligar
adb install -r -g app/build/outputs/apk/debug/app-debug.apk || exit 1
sh settings put system time_12_24 24; sh cmd alarm set-timezone America/Sao_Paulo; sh cmd uimode night no
sh settings put global window_animation_scale 0; sh settings put global hide_error_dialogs 1; sh input keyevent 4
cat > /tmp/preferencias.xml <<X
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map><boolean name="boas_vindas_ok" value="true"/><boolean name="dica_vista" value="true"/><boolean name="jarvis_escuta" value="false"/>
<boolean name="tela_limpa_v1" value="true"/><boolean name="pin_jarvis_v1" value="true"/><string name="nome_piloto">Teste</string><string name="jarvis_voz3">celular</string>
<set name="botoes_mapa"><string>jarvis</string><string>tema</string><string>satelite</string></set></map>
X
adb push /tmp/preferencias.xml /data/local/tmp/p.xml >/dev/null
sh "run-as $P mkdir -p shared_prefs; run-as $P sh -c 'cat /data/local/tmp/p.xml > shared_prefs/preferencias.xml'"
# a pasta tem de ser criada pelo próprio app, senão ele não consegue escrever nela e fecha
gps $LON $LAT; sh am start -n $P/.MainActivity >/dev/null; sleep 12; sh am force-stop $P
adb push seg/W45_S25.rd5 /sdcard/Android/data/$P/files/brouter/segments4/ >/dev/null
sh dumpsys deviceidle whitelist +$P >/dev/null
gps $LON $LAT; sh logcat -c
sh am start -n $P/.MainActivity >/dev/null; for i in 1 2 3 4 5 6; do sleep 3; gps $LON $LAT; done
dump | grep -q "responding" && t "Wait"; sleep 2
t "Agora n" 2>/dev/null
fim() {
  sh logcat -d -b crash | head -30 > $S/crash.txt; dump > $S/ultima.xml; ls -la $S
  if grep -q "FATAL EXCEPTION" $S/crash.txt; then echo "BUSCA O APP FECHOU"; grep -m3 -A4 "FATAL" $S/crash.txt; exit 1; fi
  echo "BUSCA sem fechar"; exit 0; }
if [ "$TELAS" = nav ]; then # so a navegacao: dirige pela rota e fotografa as bifurcacoes
  if [ "$DEST" = petropolis ]; then t "Para onde"; sh input text "Petropolis"; sleep 8; sh input keyevent 4; sleep 1; t "Petrópolis"
  else t "Para onde"; sh input text "barra%sda%stijuca"; sleep 8; sh input keyevent 4; sleep 1; t "Barra da Tijuca"; fi
  for i in $(seq 1 60); do sleep 3; dump | grep -q 'INICIAR' && break; done; foto 40_rota 8
  sh input swipe 540 2000 540 1500 400; foto 41_risco 2; t "Ver as"; foto 42_cidades 2; sh input swipe 540 1500 540 2100 300
  t "INICIAR"; sleep 10; [ "$DEST" = petropolis ] && t "Tema"; sh run-as $P cat files/rota.txt > $S/rota.txt
  grep "^H" $S/rota.txt | sed 's/^/BUSCA /'
  python3 scripts/telas/dirige.py $S; sh logcat -d | grep -oE "transito-rota.*|rota-tomtom.*|rota-desvio.*" | sort | uniq -c | head -12 | sed 's/^/BUSCA /'; fim
fi
echo "BUSCA cpu: $(sh top -b -n 2 -d 3 -o %CPU,ARGS | grep com.motorota | tail -1)"
if [ "$TELAS" = bateria ]; then . scripts/telas/bateria.sh; fim; fi
foto 01_inicio 6
# areas de risco de longe: Costa Barros/Madureira e Belford Roxo (toque + arrasto = zoom para longe)
for l in "costabarros -43.3680 -22.8180" "belford -43.3990 -22.7640" "imbarie -43.2060 -22.6420"; do set -- $l
  for _ in 1 2 3 4; do gps $2 $3; sleep 2; done; t "Minha posi"; foto 01_$1 6
  [ $1 = imbarie ] && { zoom 2; foto 01_imbarie_perto 9; t "Tema"; foto 01_imbarie_noite 6; t "Tema"; t "Minha posi"; sleep 3; }
  sh "cmd input tap 540 1500; sleep 0.05; cmd input swipe 540 1500 540 900 400"; foto 01_$1_longe 7
  [ $1 = belford ] && { t "Tema"; foto 01_belford_noite 5; t "Tema"; }; t "Minha posi"; done
for _ in 1 2 3 4; do gps $LON $LAT; sleep 2; done; t "Minha posi"; sleep 2
zoom 1; foto 02_zoom1 7
zoom 1; foto 03_zoom2 7
zoom 1; foto 04_zoom3 7
t "Tema" ; foto 05_noite 4
t "Tema"; zoom 0; t "Imagem de sat"; foto 06_satelite 8
t "Imagem de sat"; sleep 1; sh cmd input tap 540 700
i=20; for p in "Minha moto" "Di.rio" "Jarvis" "Intercomunicador" "Mapa" "Navega"; do
  t "Menu"; sleep 2; t "$p"; foto "${i}_menu" 3; i=$((i+1)); reabre; done
sh input swipe 540 1150 540 1150 1300; foto 30_segurar 4; reabre
t "Para onde"; sleep 1; sh input text "sabenauto"; foto 09_busca 7
sh input keyevent 4; t "Limpar"; t "Para onde"; sh input text "Petropolis"; sleep 7; sh input keyevent 4; sleep 1
t "Petrópolis"; for i in $(seq 1 40); do sleep 3; dump | grep -q 'INICIAR' && break; done; foto 10_rota 12
t "INICIAR"; sleep 12
for i in $(seq 0 14); do gps $(python3 -c "print($LON+0.00022*$i)") $(python3 -c "print($LAT+0.00016*$i)"); sleep 1; done; foto 11_navegando 1
fim
