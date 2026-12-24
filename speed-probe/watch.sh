#!/bin/bash
# Throwaway: the Mac's load, memory and test processes every 10 s, till the probe's end.
out=$1; rm -f "$out.stop"
( for i in $(seq 1 540); do
    [ -e "$out.stop" ] && break
    free=$(vm_stat | awk '/page size of/{p=$8} /Pages free|Pages inactive|Pages speculative|Pages purgeable/{gsub(/\./,"",$NF); n+=$NF} END{printf "%d", n*p/1048576}')
    echo "$(date -u +%T) load $(sysctl -n vm.loadavg) free+inactive ${free} MB swap $(sysctl -n vm.swapusage | awk '{print $6}') $(ps -Ao rss,%cpu,args | awk '/test.kexe/ && !/simctl|awk/{r+=$1; c+=$2; n++} END{printf "test processes %d, %d MB, %d%% CPU", n, r/1024, c}')"
    sleep 10
  done ) > "$out" 2>&1 < /dev/null &
disown
