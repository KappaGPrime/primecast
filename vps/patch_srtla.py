#!/usr/bin/env python3
# Correzione a srtla_rec (BELABOX): se la risposta alla registrazione (REG2) si perde per strada, il
# telefono riprova dallo stesso indirizzo e srtla_rec lo rifiutava per 10 secondi («group registration
# failed»): sul 5G la diretta partiva con 10-20 secondi di ritardo. Ora, se è lo stesso telefono (stessa
# prima metà dell'ID) e il gruppo non ha ancora collegamenti, gli si ridà la stessa risposta.
import sys

p = sys.argv[1]
s = open(p).read()
old = "  if (ret != -1) goto err;\n\n  // Allocate the group"
new = """  if (ret != -1) {
    if (ret == 0 && g != NULL && g->conns == NULL && memcmp(g->id, in_buf + 2, SRTLA_ID_LEN / 2) == 0) {
      char again[SRTLA_TYPE_REG2_LEN];
      uint16_t h2 = htobe16(SRTLA_TYPE_REG2);
      memcpy(again, &h2, sizeof(h2));
      memcpy(again + sizeof(h2), g->id, SRTLA_ID_LEN);
      sendto(srtla_sock, &again, sizeof(again), 0, addr, addr_len);
      info("%s:%d: group %p registered again (lost reply)\\n", print_addr(addr), port_no(addr), g);
      return 0;
    }
    goto err;
  }

  // Allocate the group"""
if new in s:
    sys.exit(0)
if old not in s:
    print("srtla_rec: correzione non applicabile (versione cambiata)")
    sys.exit(0)
open(p, "w").write(s.replace(old, new, 1))
print("srtla_rec: correzione della registrazione applicata")
