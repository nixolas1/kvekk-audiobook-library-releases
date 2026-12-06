# Synthetic Libro.fm transfer fixture

`generated-tone.m4b` is five seconds of generated 440 Hz sine-wave AAC audio, created with:

```sh
ffmpeg -f lavfi -i 'sine=frequency=440:duration=5' -c:a aac -b:a 64k generated-tone.m4b
```

It contains no provider recording. `LibroOwnedDownloadTest` serves it through an in-process HTTP interceptor with constructed account ownership and delivery responses. It verifies the real native resolver, durable queue, publication, target attachment and local Media3 playback, not a live Libro.fm download or audible speaker output.
