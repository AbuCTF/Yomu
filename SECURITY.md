# Security

Yomu opens files that come from anywhere, so a file that crashes it, fills the phone or gets at something else is a security problem.

Please report it in private, with [Report a vulnerability](../../security/advisories/new), and add the file if you can. The newest version is the only one that gets fixes.

Yomu sees only the folders and files that you pick. It asks for two permissions at most: to show notes about downloads, and on Android 17 to reach a server at home that you add.

## Is it the real one?

Every release is signed with the same key. `apksigner verify --print-certs` shows this SHA-256 digest of its certificate:

```
dbdc88720e66e2ecb489cd94ee5ce9bafb926da969f1463b260c9742be963079
```
