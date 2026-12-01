#!/usr/bin/env python3
"""Seeds a folder as a torrent on 0.0.0.0:6881 for the emulator test.

Writes the magnet link (with the host address the emulator sees, 10.0.2.2) to argv[2].
"""
import os
import sys
import time

import libtorrent as lt

folder = os.path.abspath(sys.argv[1])
magnet_out = sys.argv[2]
parent = os.path.dirname(folder)

fs = lt.file_storage()
lt.add_files(fs, folder)
t = lt.create_torrent(fs, 65536)  # small pieces: many pieces, like a real streaming session
t.set_creator("magnet-streamer CI")
lt.set_piece_hashes(t, parent)
torrent_path = os.path.join(parent, "test-library.torrent")
with open(torrent_path, "wb") as f:
    f.write(lt.bencode(t.generate()))

info = lt.torrent_info(torrent_path)
ih = str(info.info_hashes().v1)
ses = lt.session({
    "listen_interfaces": "0.0.0.0:6881",
    "enable_dht": False,
    "enable_lsd": False,
    "enable_upnp": False,
    "enable_natpmp": False,
})
h = ses.add_torrent({"ti": info, "save_path": parent, "flags": lt.torrent_flags.seed_mode})

magnet = f"magnet:?xt=urn:btih:{ih}&dn=TestLibrary&x.pe=10.0.2.2:6881"
with open(magnet_out, "w") as f:
    f.write(magnet)
print("seeding", info.num_files(), "files,", info.num_pieces(), "pieces:", magnet, flush=True)

while True:
    time.sleep(10)
    s = h.status()
    print(f"seeder: peers={s.num_peers} up={s.total_upload} state={s.state}", flush=True)
