#!/bin/bash
# Abre todas as telas/diálogos do app e confere se nada fecha.
# Botão que não aparece = FALHA (antes só avisava "não achei" e seguia: passava sem testar nada).
# Uso: bash scripts/testes/varredura_telas.sh   (emulador "mototeste" ligado, APK de teste instalado)
export MSYS_NO_PATHCONV=1 ANDROID_SERIAL=emulator-5554
A="C:/Users/tikto/Android/Sdk/platform-tools/adb.exe"
S="${S:-C:/Users/tikto/AppData/Local/Temp/motorota_varredura}"; mkdir -p "$S"
falhas=0

dump() { $A shell uiautomator dump /sdcard/u.xml >/dev/null; $A shell cat /sdcard/u.xml; }
alive() {
  local pid=$($A shell pidof com.motorota | tr -d '\r')
  local c=$($A logcat -d -b crash | grep -c "FATAL EXCEPTION")
  if [ -z "$pid" ] || [ "$c" != "0" ]; then echo "  !! FECHOU em: $1"; $A logcat -d -b crash | grep -E "Exception|at com.motorota" | head -6; exit 1; fi
  echo "  ok: $1"
}
# toca no elemento cujo texto OU descrição (ícone) é exatamente $1; espera até 8 s ele aparecer
t() {
  local b=""
  for _ in 1 2 3 4; do
    b=$(dump | grep -oE "(text|content-desc)=\"$1\"[^>]*bounds=\"\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]\"" | head -1 | grep -oE 'bounds="[^"]*"' | grep -oE '[0-9]+' | tr '\n' ' ')
    [ -n "$b" ] && break; sleep 2
  done
  if [ -z "$b" ]; then echo "  XX nao achei: $1"; falhas=$((falhas+1)); $A exec-out screencap -p > "$S/falha_$falhas.png"; return 1; fi
  set -- $b; $A shell input tap $(( ($1+$3)/2 )) $(( ($2+$4)/2 ))
}
segurar() { $A shell input swipe $1 $2 $1 $2 1500; sleep 2; }
# volta até o mapa (principal ou com a rota aberta)
# (a busca "Para onde vamos?" fica na árvore até por baixo de outras telas: quem diz "estou numa tela" é o botão Voltar)
inicio() {
  for _ in 1 2 3 4 5; do
    local x=$(dump)
    if ! echo "$x" | grep -q 'content-desc="Voltar"' && ! echo "$x" | grep -q 'text="Fechar"' && echo "$x" | grep -qE 'content-desc="Menu"|text="INICIAR"'; then return 0; fi
    $A shell input keyevent 4; sleep 1
  done
  echo "  XX nao voltei ao mapa"; falhas=$((falhas+1))
}
foto() { $A exec-out screencap -p > "$S/$1.png"; }
abrir_menu() { t "Menu"; sleep 2; dump | grep -q "text=\"$1\"" || { $A shell input swipe 540 1800 540 700 300; sleep 1; }; t "$1"; }

$A shell am force-stop com.motorota
$A logcat -c; $A logcat -c -b crash
$A emu geo fix -43.1729 -22.9068 >/dev/null
$A shell am start -n com.motorota/.MainActivity >/dev/null; sleep 9
dump | grep -q 'content-desc="Agora não"' && { t "Agora não"; sleep 1; echo "  (fechei aviso de atualizacao)"; }
alive "abrir o app"

# ---- Menu: cada seção abre e volta ----
for sec in "Minha moto" "Diário de viagens" "Jarvis" "Aplicativos e mensagens" "Intercomunicador" "Mapa" \
           "Navegação e segurança" "Botões na tela" "Sobre e atualização" "Meus passeios" "Reportar alerta"; do
  abrir_menu "$sec" && { sleep 3; alive "menu > $sec"; foto "menu_$(echo "$sec" | tr ' /' '__')"; }
  inicio
done

# ---- Tocar e segurar no mapa ----
segurar 540 1000; alive "menu do ponto"
t "Avisar: buraco, polícia, obra…" && { sleep 2; t "Buraco"; sleep 2; alive "marcar buraco"; }
inicio
segurar 540 1000; t "Marcar área de risco" && { sleep 2; alive "marcar area de risco"; foto area_risco; }
inicio
segurar 540 1000; t "Fechar"; sleep 1; alive "fechar menu do ponto"

# ---- Rota ----
segurar 420 1200; t "Ir para cá"
for i in $(seq 1 40); do sleep 2; dump | grep -q 'text="INICIAR"' && break; done
sleep 8; alive "tracar rota"; foto rota
t "Rápida"; sleep 4; alive "trocar para Rapida"
t "Segura"; sleep 3; alive "trocar para Segura"
t "Recolher detalhes"; sleep 2; alive "recolher painel da rota"
t "Inverter partida e destino"; sleep 12; alive "inverter partida e destino"
t "Inverter partida e destino"; sleep 12; alive "desinverter"

# ---- Navegação ----
t "INICIAR"
# partida trocada: o app recalcula a partir do GPS antes de guiar (pode levar vários segundos)
for i in $(seq 1 20); do sleep 2; dump | grep -q 'text="Geral"' && break; done; alive "iniciar navegacao"
for i in $(seq 0 12); do $A emu geo fix $(python -c "print(-43.1729-0.00025*$i)") $(python -c "print(-22.9068+0.0001*$i)") >/dev/null; sleep 1; done
foto navegacao; alive "andar na navegacao"
t "Geral"; sleep 3; foto geral; alive "visao geral"
t "Reportar alerta na via" && { sleep 2; alive "reportar na navegacao"; t "Cancelar"; sleep 1; }
t "Menu"; sleep 2; alive "menu na navegacao"; t "Visão geral"; sleep 2; alive "visao geral pelo menu"
t "Menu"; sleep 2; t "Encerrar navegação"; sleep 3; alive "encerrar navegacao"; foto resumo
dump | grep -q 'text="Resumo da viagem"' && { t "Salvar"; sleep 2; alive "salvar resumo da viagem"; }
t "Cancelar rota"; sleep 2; alive "cancelar rota"

if [ "$falhas" != "0" ]; then echo "VARREDURA COM $falhas BOTAO(OES) NAO ENCONTRADO(S) - prints em $S"; exit 1; fi
echo "VARREDURA COMPLETA SEM FECHAR"
