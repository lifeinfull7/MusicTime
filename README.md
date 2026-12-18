# 音乐时光 (MusicTime)

纯无网络、不抢音频焦点、支持与抖音 / TikTok / YouTube / Bilibili 同时播放且不被打断的本地离线安卓音乐播放器。

## 上传到 GitHub 自动打包步骤
1. 新建仓库 `MusicTime`。
2. 在 Codespaces 中上传 `MusicTime-Android.zip`，执行：
   ```bash
   unzip -o MusicTime-Android.zip
   rm -f MusicTime-Android.zip
   git add .
   git commit -m "Init MusicTime v1.0"
   git push origin main
   ```
3. 打开仓库 **Actions -> Build MusicTime APK**，等待绿灯后在 **Artifacts** 下载 `MusicTime-Release-APK`，**先解压再安装** `app-release.apk`。
