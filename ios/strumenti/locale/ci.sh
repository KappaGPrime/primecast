#!/bin/bash
# aspetta l'ultima esecuzione «iPhone» e scarica le foto in /tmp/ios/sim
cd /home/claude/primecast; for i in $(seq 1 ${1:-19}); do r=$(gh api 'repos/KappaGPrime/primecast/actions/workflows/ios.yaml/runs?branch=ios&per_page=1' --jq '.workflow_runs[]|"\(.id) \(.status) \(.conclusion) \(.head_sha[0:7])"'); case "$r" in *completed*) break;; esac; sleep 30; done; echo "$r"
set -- $r; J=$(gh api repos/KappaGPrime/primecast/actions/runs/$1/jobs --jq '.jobs[0].id'); gh api repos/KappaGPrime/primecast/actions/jobs/$J/logs | cut -c30- > /tmp/ios/ci.txt
git fetch -qf origin ios-foto 2>/dev/null && { rm -rf /tmp/ios/sim; mkdir -p /tmp/ios/sim; git archive FETCH_HEAD | tar x -C /tmp/ios/sim; }; ls /tmp/ios/sim | head -60
