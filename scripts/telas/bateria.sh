#!/bin/bash
# Bateria de testes no celular virtual: usa o app como gente (e como gente apressada) e aponta o que quebrar. Chamado por fotos.sh.
ok() { echo "BUSCA ok     $1"; }; ruim() { echo "BUSCA FALHOU $1"; }
vivo() { # $1 = etapa: o app continua aberto, sem erro fatal nem "não está respondendo"?
  sleep 1; local e; e=$(sh logcat -d -b crash | grep -m1 -A6 "FATAL EXCEPTION"); local a; a=$(sh logcat -d | grep -m1 "ANR in $P")
  if [ -n "$e" ]; then ruim "$1: FECHOU"; echo "$e" | sed 's/^/BUSCA      /'; sh logcat -b crash -c; reabre
  elif [ -n "$a" ]; then ruim "$1: TRAVOU"; pilha; sh logcat -c; reabre
  elif [ -z "$(sh pidof $P)" ]; then ruim "$1: processo sumiu"; reabre
  else ok "$1"; fi; }
roxo() { adb exec-out screencap -p > /tmp/r.png; python3 - <<'PY'
from PIL import Image
i = Image.open("/tmp/r.png").convert("RGB").crop((0, 400, 850, 1700)).resize((170, 260)); p = list(i.getdata())
print(round(100 * sum(1 for r, g, b in p if r - g > 14 and b - g > 14) / len(p)))
PY
}
pilha() { # onde a tela estava parada quando travou
  adb root >/dev/null 2>&1; sleep 3; sh 'ls -t /data/anr/* | head -1 | xargs cat' > /tmp/anr.txt; grep -m1 "^Subject\|^Cmd" /tmp/anr.txt | sed 's/^/BUSCA      /'
  sh logcat -d | grep -A8 -m1 "ANR in $P" | cut -c1-200 | sed 's/^/BUSCA      /'
  sed -n '/^"main"/,/^$/p' /tmp/anr.txt | grep -E "^\"main|^  (at|- |native)" | head -45 | sed 's/^/BUSCA      /'; }
mem() { sh dumpsys meminfo $P | grep -m1 "TOTAL PSS" | grep -oE '[0-9]+' | head -1; }
tem() { dump | grep -q "$1"; }
rota() { t "Para onde"; sleep 1; sh input text "$1"; sleep 8; sh input keyevent 4; sleep 1; t "$2"; for _ in $(seq 1 45); do sleep 2; tem INICIAR && ! tem "Calculando" && return 0; done; return 1; }
M0=$(mem)

if [ "$DEST" = barra ]; then echo "BUSCA so toques aleatorios"; else
# 1. liga/desliga pela legenda, e a escolha fica guardada
a=$(roxo); t "Risco de assalto"; sleep 3; b=$(roxo); foto 70_sem_risco 1
[ "$a" -gt 30 ] && [ "$b" -lt 6 ] && ok "risco desliga pela legenda ($a% -> $b% roxo)" || ruim "risco pela legenda ($a% -> $b% roxo)"
reabre; sleep 8; b=$(roxo); [ "$b" -lt 6 ] && ok "risco continua desligado ao reabrir" || ruim "risco voltou sozinho ao reabrir ($b%)"
t "Risco de assalto"; sleep 3; b=$(roxo); [ "$b" -gt 30 ] && ok "risco liga de novo ($b%)" || ruim "risco nao voltou ($b%)"
t "Trânsito lento"; sleep 2; foto 71_sem_transito 1; t "Trânsito lento"; vivo "legenda"

# 2. trocar tudo depressa
for _ in 1 2 3 4 5 6; do t "Tema"; t "Imagem de sat"; done; vivo "tema e satelite 6x seguidas"; reabre
# 3. busca estranha
t "Para onde"; sh input text "zzqqxxw"; for _ in $(seq 1 12); do tem "Nada encontrado" && break; done; tem "Nada encontrado" && ok "avisa quando nao acha nada" || ruim "busca sem resultado nao avisa"; foto 72_busca_nada 0; sh input keyevent 4; reabre
t "Para onde"; sh input text "%27%3B--%s%25%s\\&"; sleep 4; vivo "busca com simbolos"; reabre
# 4. girar o celular
sh settings put system accelerometer_rotation 0
gira() { sh settings put system user_rotation $1; sleep 3; }
gira 1; foto 73_deitado_mapa 2; vivo "deitado no mapa"; gira 0
rota "Petropolis" "Petrópolis" && ok "rota calculada" || ruim "rota nao terminou"
gira 1; foto 74_deitado_rota 3; vivo "deitado na rota"; gira 0
for m in "Segura" "Rápida" "Desempenho"; do t "$m"; sleep 1; done; vivo "trocar de modo"
# 5. navegar: dois toques em iniciar, girar, sair e voltar, tela apagada
t "INICIAR"; t "INICIAR" 2>/dev/null; sleep 8
anda() { for i in $(seq $1 $2); do gps $(python3 -c "print($LON+0.00020*$i)") $(python3 -c "print($LAT-0.00012*$i)"); sleep 0.8; done; }
anda 0 12; vivo "navegando"; gira 1; anda 12 16; foto 75_deitado_nav 0; vivo "deitado navegando"; gira 0
sh input keyevent 3; sleep 3; anda 12 20; sh am start -n $P/.MainActivity >/dev/null; sleep 3; tem "chegada" && ok "voltou para a navegacao depois do inicio do celular" || ruim "perdeu a navegacao ao sair e voltar"
sh input keyevent 26; sleep 4; anda 20 26; sh input keyevent 26; sleep 2; sh input keyevent 82; sleep 3; vivo "tela apagada navegando"; foto 76_nav_volta 1
t "Risco" 2>/dev/null; t "Geral"; sleep 3; foto 77_geral 1; vivo "visao geral"
# 6. sem internet no meio da viagem e rota sem internet
sh cmd connectivity airplane-mode enable; sleep 3; anda 26 40; foto 78_nav_sem_internet 1; vivo "sem internet navegando"
sh am force-stop $P; reabre; sleep 6; vivo "abrir sem internet"; foto 79_mapa_sem_internet 1
rota "Petropolis" "Petrópolis" && ok "rota sem internet" || { ruim "rota sem internet nao saiu"; foto 80_rota_sem_internet 1; }
sh cmd connectivity airplane-mode disable; sleep 8; reabre
# 7. letra grande e tela pequena
sh settings put system font_scale 1.5; reabre; sleep 6; foto 81_letra_grande 2; rota "Petropolis" "Petrópolis"; foto 82_letra_grande_rota 2; t "INICIAR"; sleep 8; anda 0 6; foto 83_letra_grande_nav 1; vivo "letra grande"
sh settings put system font_scale 1.0; sh am force-stop $P
sh wm size 720x1280; sh wm density 320; reabre; sleep 6; foto 84_tela_pequena 2; rota "Petropolis" "Petrópolis"; foto 85_tela_pequena_rota 2; t "INICIAR"; sleep 8; anda 0 6; foto 86_tela_pequena_nav 1; vivo "tela pequena"
sh wm size reset; sh wm density reset; sh am force-stop $P; reabre
# 8. sem permissao de GPS
sh pm revoke $P android.permission.ACCESS_FINE_LOCATION; sh pm revoke $P android.permission.ACCESS_COARSE_LOCATION; sh am start -n $P/.MainActivity >/dev/null; sleep 7; foto 87_sem_gps 1; vivo "sem permissao de GPS"
sh pm grant $P android.permission.ACCESS_FINE_LOCATION; sh pm grant $P android.permission.ACCESS_COARSE_LOCATION; reabre
fi
# 9. toques aleatorios (4 rodadas): o que um bolso ou uma crianca fariam
for s in 22 44 55 66 77; do
  sh am start -n $P/.MainActivity >/dev/null; sleep 3
  sh "monkey -p $P -s $s --throttle 60 --pct-syskeys 0 --pct-appswitch 3 --pct-touch 60 --pct-motion 20 --ignore-security-exceptions 1500" > /tmp/mk.txt 2>&1
  grep -E "CRASH|NOT RESPONDING|Short Msg|Long Msg|^// at" /tmp/mk.txt | head -8 | sed 's/^/BUSCA      /'; vivo "toques aleatorios rodada $s"
done
sh settings put system user_rotation 0; sh cmd connectivity airplane-mode disable; sh am force-stop $P; reabre; sleep 5
echo "BUSCA memoria: inicio $((M0/1024)) MB, no fim $(( $(mem)/1024 )) MB"
echo "BUSCA erros do mapa:"; sh logcat -d | grep -E "Mbgl|MapLibre" | grep -E " E |ERROR|\{.*\}\[.*\]: .*(fail|error|invalid)" | sed -E 's/^.*(E|W) (Mbgl[^:]*): //' | cut -c1-170 | sort | uniq -c | sort -rn | head -12 | sed 's/^/BUSCA   /'
echo "BUSCA avisos do app:"; sh logcat -d | grep -E " [WE] MotoRota|AndroidRuntime|StrictMode" | sed -E 's/^.* [WE] //' | cut -c1-170 | sort | uniq -c | sort -rn | head -14 | sed 's/^/BUSCA   /'
