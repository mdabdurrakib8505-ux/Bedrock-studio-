// Bedrock Studio Offline Blockbench-Compatible 3D Editor
(() => {
  "use strict";

  const bridge = window.BedrockBridge || null;

  function log(level, msg) {
    const text = "[BB:" + level + "] " + msg;
    if (level === "ERROR") console.error(text);
    else if (level === "WARN") console.warn(text);
    else console.log(text);
    if (bridge && bridge.logMessage) {
      try { bridge.logMessage(level, String(msg)); } catch (_) {}
    }
  }

  window.addEventListener("error", (ev) => {
    log("ERROR", (ev.message || "Script error") + " @ " + (ev.lineno || 0));
    setStatus("JS Error: " + (ev.message || "Unknown"));
  });

  window.addEventListener("unhandledrejection", (ev) => {
    log("ERROR", "Unhandled promise rejection: " + (ev.reason || "Unknown"));
  });

  let model = {
    format_version: "1.12.0",
    "minecraft:geometry": [{
      description: {
        identifier: "geometry.studio.custom",
        texture_width: 64,
        texture_height: 64,
        visible_bounds_width: 2,
        visible_bounds_height: 2.5
      },
      bones: [
        {
          name: "body",
          pivot: [0, 8, 0],
          rotation: [0, 0, 0],
          cubes: [{ origin: [-4, 0, -4], size: [8, 12, 8], uv: [0, 0] }]
        },
        {
          name: "head",
          parent: "body",
          pivot: [0, 12, 0],
          rotation: [0, 0, 0],
          cubes: [{ origin: [-4, 12, -4], size: [8, 8, 8], uv: [0, 16] }]
        }
      ]
    }]
  };

  let animationsDoc = {
    format_version: "1.8.0",
    animations: {
      "animation.studio.idle": {
        loop: true,
        animation_length: 2.0,
        bones: {
          head: {
            rotation: { "0.0": [0, 0, 0], "1.0": [5, 8, 0], "2.0": [0, 0, 0] }
          }
        }
      }
    }
  };

  let selectedBoneIdx = 0;
  let selectedCubeIdx = 0;
  let activeTab = "model";
  let yaw = 0.65, pitch = 0.35, zoom = 14, panX = 0, panY = -8;
  let dragMode = null, lastX = 0, lastY = 0, pinchDist = 0;
  let animPlaying = false, animTime = 0, animHandle = null;
  let paintColor = "#2ee59d";

  const canvas = document.getElementById("gl");
  const ctx = canvas.getContext("2d");
  const hud = document.getElementById("hud");

  // Offscreen texture canvas for 64x64 / custom Bedrock skin editing
  const texCanvas = document.createElement("canvas");
  texCanvas.width = 64;
  texCanvas.height = 64;
  const texCtx = texCanvas.getContext("2d");
  initDefaultTexture();

  function initDefaultTexture() {
    texCtx.fillStyle = "#1c2c38";
    texCtx.fillRect(0, 0, texCanvas.width, texCanvas.height);
    texCtx.fillStyle = "#2ee59d";
    texCtx.fillRect(0, 0, 32, 16);
    texCtx.fillStyle = "#38bdf8";
    texCtx.fillRect(0, 16, 32, 16);
    renderUvPreview();
  }

  function setStatus(text) {
    const el = document.getElementById("status");
    if (el) el.textContent = text;
  }

  function currentGeo() {
    if (!model["minecraft:geometry"] || !model["minecraft:geometry"].length) {
      model["minecraft:geometry"] = [{
        description: { identifier: "geometry.studio.custom", texture_width: 64, texture_height: 64 },
        bones: [{ name: "root", pivot: [0, 0, 0], rotation: [0, 0, 0], cubes: [] }]
      }];
    }
    return model["minecraft:geometry"][0];
  }

  function resize() {
    const parent = canvas.parentElement;
    if (!parent) return;
    const r = parent.getBoundingClientRect();
    if (r.width < 2 || r.height < 2) {
      requestAnimationFrame(resize);
      return;
    }
    const dpr = Math.min(window.devicePixelRatio || 1, 2);
    canvas.width = Math.max(1, Math.floor(r.width * dpr));
    canvas.height = Math.max(1, Math.floor(r.height * dpr));
    draw();
  }
  window.addEventListener("resize", resize);
  if (typeof ResizeObserver !== "undefined" && canvas.parentElement) {
    new ResizeObserver(() => resize()).observe(canvas.parentElement);
  }

  function degToRad(d) { return (d || 0) * Math.PI / 180; }

  function rotateAroundPivot(pt, pivot, rotDeg) {
    if (!rotDeg) return pt;
    const rx = degToRad(rotDeg[0]), ry = degToRad(rotDeg[1]), rz = degToRad(rotDeg[2]);
    let x = pt[0] - pivot[0], y = pt[1] - pivot[1], z = pt[2] - pivot[2];
    // X
    if (rx !== 0) {
      const c = Math.cos(rx), s = Math.sin(rx);
      const ny = y * c - z * s, nz = y * s + z * c;
      y = ny; z = nz;
    }
    // Y
    if (ry !== 0) {
      const c = Math.cos(ry), s = Math.sin(ry);
      const nx = x * c + z * s, nz = -x * s + z * c;
      x = nx; z = nz;
    }
    // Z
    if (rz !== 0) {
      const c = Math.cos(rz), s = Math.sin(rz);
      const nx = x * c - y * s, ny = x * s + y * c;
      x = nx; y = ny;
    }
    return [x + pivot[0], y + pivot[1], z + pivot[2]];
  }

  function sampleAnimRot(boneName) {
    const animKeys = Object.keys(animationsDoc.animations || {});
    if (!animKeys.length || !animPlaying && animTime === 0) return [0, 0, 0];
    const anim = animationsDoc.animations[animKeys[0]];
    const ch = anim && anim.bones && anim.bones[boneName];
    if (!ch || !ch.rotation) return [0, 0, 0];
    if (Array.isArray(ch.rotation)) return ch.rotation;
    const times = Object.keys(ch.rotation).map(Number).filter(n => !isNaN(n)).sort((a, b) => a - b);
    if (!times.length) return [0, 0, 0];
    if (animTime <= times[0]) return ch.rotation[String(times[0])] || ch.rotation[times[0].toFixed(1)] || [0,0,0];
    if (animTime >= times[times.length - 1]) {
      const k = times[times.length - 1];
      return ch.rotation[String(k)] || ch.rotation[k.toFixed(1)] || [0,0,0];
    }
    for (let i = 0; i < times.length - 1; i++) {
      const t0 = times[i], t1 = times[i + 1];
      if (animTime >= t0 && animTime <= t1) {
        const f = (animTime - t0) / Math.max(0.0001, t1 - t0);
        const v0 = ch.rotation[String(t0)] || ch.rotation[t0.toFixed(1)] || [0,0,0];
        const v1 = ch.rotation[String(t1)] || ch.rotation[t1.toFixed(1)] || [0,0,0];
        return [
          v0[0] + (v1[0] - v0[0]) * f,
          v0[1] + (v1[1] - v0[1]) * f,
          v0[2] + (v1[2] - v0[2]) * f
        ];
      }
    }
    return [0, 0, 0];
  }

  function applyBoneHierarchy(pt, bone, boneMap) {
    const animRot = sampleAnimRot(bone.name);
    const rot = [
      (bone.rotation ? bone.rotation[0] : 0) + animRot[0],
      (bone.rotation ? bone.rotation[1] : 0) + animRot[1],
      (bone.rotation ? bone.rotation[2] : 0) + animRot[2]
    ];
    let p = rotateAroundPivot(pt, bone.pivot || [0, 0, 0], rot);
    if (bone.parent && boneMap[bone.parent]) {
      p = applyBoneHierarchy(p, boneMap[bone.parent], boneMap);
    }
    return p;
  }

  function projectPoint(x, y, z) {
    const cy = Math.cos(yaw), sy = Math.sin(yaw);
    const cp = Math.cos(pitch), sp = Math.sin(pitch);
    const tx = x + panX, ty = y + panY, tz = z;
    const rx = tx * cy - tz * sy;
    const rz1 = tx * sy + tz * cy;
    const ry = ty * cp - rz1 * sp;
    const rz = ty * sp + rz1 * cp;
    const dist = Math.max(5, 36 - zoom);
    const scale = (Math.min(canvas.width, canvas.height) * 0.9) / Math.max(2, dist + rz * 0.35 + 12);
    return {
      x: canvas.width / 2 + rx * scale,
      y: canvas.height / 2 - ry * scale,
      depth: rz
    };
  }

  function draw() {
    ctx.fillStyle = "#0b1014";
    ctx.fillRect(0, 0, canvas.width, canvas.height);

    // Axis + grid
    ctx.lineWidth = 1;
    for (let i = -16; i <= 16; i += 4) {
      ctx.strokeStyle = i === 0 ? "#2c465c" : "#18242e";
      const a = projectPoint(i, 0, -16), b = projectPoint(i, 0, 16);
      ctx.beginPath(); ctx.moveTo(a.x, a.y); ctx.lineTo(b.x, b.y); ctx.stroke();
      const c = projectPoint(-16, 0, i), d = projectPoint(16, 0, i);
      ctx.beginPath(); ctx.moveTo(c.x, c.y); ctx.lineTo(d.x, d.y); ctx.stroke();
    }

    // X (Red) / Y (Green) / Z (Blue) Origin Axes
    const o = projectPoint(0, 0, 0);
    const axX = projectPoint(8, 0, 0), axY = projectPoint(0, 8, 0), axZ = projectPoint(0, 0, 8);
    [[axX, "#ff5c77"], [axY, "#2ee59d"], [axZ, "#38bdf8"]].forEach(([end, col]) => {
      ctx.strokeStyle = col;
      ctx.lineWidth = 2;
      ctx.beginPath(); ctx.moveTo(o.x, o.y); ctx.lineTo(end.x, end.y); ctx.stroke();
    });

    const geo = currentGeo();
    const bones = geo.bones || [];
    const boneMap = {};
    bones.forEach(b => { boneMap[b.name] = b; });

    const faces = [];
    bones.forEach((bone, bIdx) => {
      (bone.cubes || []).forEach((cube, cIdx) => {
        const inf = cube.inflate || 0;
        const [ox, oy, oz] = cube.origin || [0, 0, 0];
        const [sx, sy, sz] = cube.size || [4, 4, 4];
        const rawCorners = [
          [ox - inf, oy - inf, oz - inf],
          [ox + sx + inf, oy - inf, oz - inf],
          [ox + sx + inf, oy + sy + inf, oz - inf],
          [ox - inf, oy + sy + inf, oz - inf],
          [ox - inf, oy - inf, oz + sz + inf],
          [ox + sx + inf, oy - inf, oz + sz + inf],
          [ox + sx + inf, oy + sy + inf, oz + sz + inf],
          [ox - inf, oy + sy + inf, oz + sz + inf]
        ].map(pt => {
          const local = cube.rotation ? rotateAroundPivot(pt, cube.pivot || bone.pivot || [0,0,0], cube.rotation) : pt;
          const world = applyBoneHierarchy(local, bone, boneMap);
          return projectPoint(world[0], world[1], world[2]);
        });

        const quads = [[0,1,2,3], [4,5,6,7], [0,1,5,4], [2,3,7,6], [1,2,6,5], [0,3,7,4]];
        const isSel = (bIdx === selectedBoneIdx && cIdx === selectedCubeIdx);
        quads.forEach((q, qIdx) => {
          const avgDepth = (rawCorners[q[0]].depth + rawCorners[q[1]].depth + rawCorners[q[2]].depth + rawCorners[q[3]].depth) / 4;
          faces.push({ pts: q.map(i => rawCorners[i]), depth: avgDepth, isSel, shade: 0.72 + (qIdx % 3) * 0.1 });
        });
      });
    });

    faces.sort((a, b) => a.depth - b.depth);
    faces.forEach(f => {
      ctx.beginPath();
      ctx.moveTo(f.pts[0].x, f.pts[0].y);
      for (let i = 1; i < 4; i++) ctx.lineTo(f.pts[i].x, f.pts[i].y);
      ctx.closePath();
      ctx.fillStyle = f.isSel
        ? `rgba(46, 229, 157, ${0.46 * f.shade})`
        : `rgba(56, 189, 248, ${0.30 * f.shade})`;
      ctx.fill();
      ctx.strokeStyle = f.isSel ? "#2ee59d" : "#5cc8f8";
      ctx.lineWidth = f.isSel ? 2 : 1;
      ctx.stroke();
    });

    // Selected bone pivot marker
    const selBone = bones[selectedBoneIdx];
    if (selBone && selBone.pivot) {
      const pw = selBone.parent && boneMap[selBone.parent]
        ? applyBoneHierarchy(selBone.pivot, boneMap[selBone.parent], boneMap)
        : selBone.pivot;
      const pp = projectPoint(pw[0], pw[1], pw[2]);
      ctx.fillStyle = "#fbbf24";
      ctx.beginPath();
      ctx.arc(pp.x, pp.y, 4, 0, Math.PI * 2);
      ctx.fill();
    }

    if (hud) {
      const totalCubes = bones.reduce((acc, b) => acc + ((b.cubes || []).length), 0);
      hud.textContent = `${geo.description?.identifier || "geo"} • ${bones.length} bones • ${totalCubes} cubes`;
    }
  }

  function renderInspector() {
    const geo = currentGeo();
    const bones = geo.bones || [];
    if (selectedBoneIdx >= bones.length) selectedBoneIdx = Math.max(0, bones.length - 1);

    const chipsEl = document.getElementById("boneChips");
    if (chipsEl) {
      chipsEl.innerHTML = "";
      bones.forEach((b, i) => {
        const btn = document.createElement("button");
        btn.className = "chip" + (i === selectedBoneIdx ? " sel" : "");
        btn.textContent = `${b.name} (${(b.cubes || []).length})`;
        btn.onclick = () => { selectedBoneIdx = i; selectedCubeIdx = 0; renderInspector(); draw(); };
        chipsEl.appendChild(btn);
      });
    }

    const cubeChips = document.getElementById("cubeChips");
    const bone = bones[selectedBoneIdx];
    const cubes = (bone && bone.cubes) || [];
    if (selectedCubeIdx >= cubes.length) selectedCubeIdx = Math.max(0, cubes.length - 1);

    if (cubeChips) {
      cubeChips.innerHTML = "";
      cubes.forEach((c, idx) => {
        const btn = document.createElement("button");
        btn.className = "chip" + (idx === selectedCubeIdx ? " sel" : "");
        btn.textContent = `Cube ${idx + 1}`;
        btn.onclick = () => { selectedCubeIdx = idx; renderInspector(); draw(); };
        cubeChips.appendChild(btn);
      });
    }

    const ed = document.getElementById("cubeEditor");
    const cube = cubes[selectedCubeIdx];
    if (ed) {
      if (!bone) {
        ed.innerHTML = "<span style='color:var(--muted)'>Add a bone to start modeling</span>";
      } else {
        bone.pivot = bone.pivot || [0, 0, 0];
        bone.rotation = bone.rotation || [0, 0, 0];
        let html = `
          <div class="row">
            <label class="field">Bone <input type="text" value="${bone.name}" onchange="window.bbApi.renameBone(this.value)"></label>
            <label class="field">Pivot
              <input type="number" value="${bone.pivot[0]}" onchange="window.bbApi.updateBone('pivot',0,this.value)">
              <input type="number" value="${bone.pivot[1]}" onchange="window.bbApi.updateBone('pivot',1,this.value)">
              <input type="number" value="${bone.pivot[2]}" onchange="window.bbApi.updateBone('pivot',2,this.value)">
            </label>
            <label class="field">Rot
              <input type="number" value="${bone.rotation[0]}" onchange="window.bbApi.updateBone('rotation',0,this.value)">
              <input type="number" value="${bone.rotation[1]}" onchange="window.bbApi.updateBone('rotation',1,this.value)">
              <input type="number" value="${bone.rotation[2]}" onchange="window.bbApi.updateBone('rotation',2,this.value)">
            </label>
          </div>
        `;
        if (cube) {
          cube.uv = Array.isArray(cube.uv) ? cube.uv : [0, 0];
          html += `
            <div class="row">
              <label class="field">Origin
                <input type="number" value="${cube.origin[0]}" onchange="window.bbApi.updateCube('origin',0,this.value)">
                <input type="number" value="${cube.origin[1]}" onchange="window.bbApi.updateCube('origin',1,this.value)">
                <input type="number" value="${cube.origin[2]}" onchange="window.bbApi.updateCube('origin',2,this.value)">
              </label>
              <label class="field">Size
                <input type="number" value="${cube.size[0]}" onchange="window.bbApi.updateCube('size',0,this.value)">
                <input type="number" value="${cube.size[1]}" onchange="window.bbApi.updateCube('size',1,this.value)">
                <input type="number" value="${cube.size[2]}" onchange="window.bbApi.updateCube('size',2,this.value)">
              </label>
              <label class="field">UV
                <input type="number" value="${cube.uv[0] || 0}" onchange="window.bbApi.updateCube('uv',0,this.value)">
                <input type="number" value="${cube.uv[1] || 0}" onchange="window.bbApi.updateCube('uv',1,this.value)">
              </label>
            </div>
          `;
        } else {
          html += "<span style='color:var(--muted)'>No cubes in this bone yet. Tap + Cube.</span>";
        }
        ed.innerHTML = html;
      }
    }

    const idInput = document.getElementById("geoIdInput");
    if (idInput && geo.description) idInput.value = geo.description.identifier || "geometry.studio.custom";
  }

  function renderUvPreview() {
    const uvCanvas = document.getElementById("uvCanvas");
    if (!uvCanvas) return;
    const uctx = uvCanvas.getContext("2d");
    uctx.imageSmoothingEnabled = false;
    uctx.clearRect(0, 0, uvCanvas.width, uvCanvas.height);
    uctx.drawImage(texCanvas, 0, 0, uvCanvas.width, uvCanvas.height);
  }

  function markDirty() {
    if (bridge && bridge.notifyDirty) {
      try { bridge.notifyDirty(true); } catch (_) {}
    }
  }

  window.bbApi = {
    switchTab(tab) {
      activeTab = tab;
      document.querySelectorAll(".tab-btn").forEach(b => b.classList.toggle("active", b.dataset.tab === tab));
      document.querySelectorAll(".tab-panel").forEach(p => p.classList.toggle("hidden", p.id !== "panel-" + tab));
      if (tab === "uv") renderUvPreview();
    },
    setGeoId(id) {
      const g = currentGeo();
      g.description = g.description || {};
      g.description.identifier = id.trim() || "geometry.studio.custom";
      markDirty();
      draw();
    },
    renameBone(name) {
      const b = currentGeo().bones[selectedBoneIdx];
      if (b && name.trim()) { b.name = name.trim(); markDirty(); renderInspector(); draw(); }
    },
    updateBone(field, axis, val) {
      const b = currentGeo().bones[selectedBoneIdx];
      if (!b) return;
      b[field] = b[field] || [0, 0, 0];
      b[field][axis] = parseFloat(val) || 0;
      markDirty();
      draw();
    },
    updateCube(field, axis, val) {
      const cube = currentGeo().bones[selectedBoneIdx]?.cubes?.[selectedCubeIdx];
      if (!cube) return;
      cube[field] = cube[field] || [0, 0, 0];
      cube[field][axis] = parseFloat(val) || 0;
      markDirty();
      draw();
    },
    addBone() {
      const geo = currentGeo();
      const idx = geo.bones.length + 1;
      const parent = geo.bones[selectedBoneIdx]?.name;
      geo.bones.push({ name: "bone_" + idx, parent: parent || undefined, pivot: [0, 8, 0], rotation: [0, 0, 0], cubes: [{ origin: [-2, 6, -2], size: [4, 4, 4], uv: [0, 0] }] });
      selectedBoneIdx = geo.bones.length - 1;
      selectedCubeIdx = 0;
      markDirty();
      renderInspector();
      draw();
    },
    addCube() {
      const bone = currentGeo().bones[selectedBoneIdx];
      if (!bone) return;
      bone.cubes = bone.cubes || [];
      bone.cubes.push({ origin: [-2, 0, -2], size: [4, 4, 4], uv: [0, 0] });
      selectedCubeIdx = bone.cubes.length - 1;
      markDirty();
      renderInspector();
      draw();
    },
    duplicateCube() {
      const bone = currentGeo().bones[selectedBoneIdx];
      const cube = bone?.cubes?.[selectedCubeIdx];
      if (!cube) return;
      const clone = JSON.parse(JSON.stringify(cube));
      clone.origin[1] = (clone.origin[1] || 0) + 2;
      bone.cubes.push(clone);
      selectedCubeIdx = bone.cubes.length - 1;
      markDirty();
      renderInspector();
      draw();
    },
    deleteSelected() {
      const geo = currentGeo();
      const bone = geo.bones[selectedBoneIdx];
      if (!bone) return;
      if (bone.cubes && bone.cubes.length > 0) {
        bone.cubes.splice(selectedCubeIdx, 1);
        selectedCubeIdx = Math.max(0, selectedCubeIdx - 1);
      } else if (geo.bones.length > 1) {
        geo.bones.splice(selectedBoneIdx, 1);
        selectedBoneIdx = Math.max(0, selectedBoneIdx - 1);
      }
      markDirty();
      renderInspector();
      draw();
    },
    resetCamera() { yaw = 0.65; pitch = 0.35; zoom = 14; panX = 0; panY = -8; draw(); },
    setPaintColor(c) { paintColor = c; },
    paintUvAt(clientX, clientY) {
      const uvCanvas = document.getElementById("uvCanvas");
      const r = uvCanvas.getBoundingClientRect();
      const px = Math.floor(((clientX - r.left) / r.width) * texCanvas.width);
      const py = Math.floor(((clientY - r.top) / r.height) * texCanvas.height);
      if (px >= 0 && py >= 0 && px < texCanvas.width && py < texCanvas.height) {
        texCtx.fillStyle = paintColor;
        texCtx.fillRect(px, py, 2, 2);
        renderUvPreview();
        markDirty();
      }
    },
    toggleAnim() {
      animPlaying = !animPlaying;
      const btn = document.getElementById("animPlayBtn");
      if (btn) btn.textContent = animPlaying ? "Pause Anim" : "Play Anim";
      if (animPlaying) {
        let lastTs = performance.now();
        const step = (now) => {
          if (!animPlaying) return;
          animTime = (animTime + (now - lastTs) / 1000) % 2.0;
          lastTs = now;
          const slider = document.getElementById("animTimeSlider");
          if (slider) slider.value = animTime.toFixed(2);
          draw();
          animHandle = requestAnimationFrame(step);
        };
        animHandle = requestAnimationFrame(step);
      } else if (animHandle) {
        cancelAnimationFrame(animHandle);
      }
    },
    setAnimTime(val) { animTime = parseFloat(val) || 0; draw(); },
    saveToProject() {
      const out = JSON.stringify(model, null, 2);
      if (bridge && bridge.saveBedrockGeometry) {
        bridge.saveBedrockGeometry(out);
        setStatus("Saved .geo.json to RP!");
      }
    },
    saveTextureToProject() {
      const dataUrl = texCanvas.toDataURL("image/png");
      if (bridge && bridge.saveTexturePngBase64) {
        bridge.saveTexturePngBase64(dataUrl);
        setStatus("Saved texture .png to RP!");
      }
    },
    saveAnimationToProject() {
      const out = JSON.stringify(animationsDoc, null, 2);
      if (bridge && bridge.saveAnimationJson) {
        bridge.saveAnimationJson(out);
        setStatus("Saved .animation.json to RP!");
      }
    },
    exportBbModel() {
      const geo = currentGeo();
      const elements = [];
      (geo.bones || []).forEach(b => (b.cubes || []).forEach((c, i) => {
        elements.push({
          name: b.name + "_" + i,
          from: c.origin,
          to: [c.origin[0] + c.size[0], c.origin[1] + c.size[1], c.origin[2] + c.size[2]],
          uv_offset: Array.isArray(c.uv) ? c.uv : [0, 0]
        });
      }));
      const bb = {
        meta: { format_version: "4.5", model_format: "bedrock" },
        name: geo.description?.identifier || "custom_model",
        resolution: { width: geo.description?.texture_width || 64, height: geo.description?.texture_height || 64 },
        elements
      };
      if (bridge && bridge.saveBbModel) {
        bridge.saveBbModel(JSON.stringify(bb, null, 2));
        setStatus("Saved .bbmodel to RP!");
      }
    },
    copyJsonToClipboard() {
      const out = JSON.stringify(model, null, 2);
      if (bridge && bridge.copyText) {
        bridge.copyText(out);
        setStatus("Geometry JSON copied!");
      } else if (navigator.clipboard) {
        navigator.clipboard.writeText(out);
      }
    }
  };

  // Expose top-level functions for Android evaluateJavascript compatibility
  window.addCube = () => window.bbApi.addCube();
  window.addBone = () => window.bbApi.addBone();
  window.deleteSelected = () => window.bbApi.deleteSelected();
  window.resetCamera = () => window.bbApi.resetCamera();
  window.saveToProject = () => window.bbApi.saveToProject();
  window.exportBbModel = () => window.bbApi.exportBbModel();

  window.loadModelFromHost = function (jsonStr) {
    try {
      if (!jsonStr) return;
      const parsed = JSON.parse(jsonStr);
      if (Array.isArray(parsed["minecraft:geometry"]) && parsed["minecraft:geometry"].length) {
        model = parsed;
      } else if (parsed.elements) {
        const cubes = parsed.elements.map(e => {
          const from = e.from || [0, 0, 0], to = e.to || [4, 4, 4];
          return {
            origin: [from[0], from[1], from[2]],
            size: [to[0] - from[0], to[1] - from[1], to[2] - from[2]],
            uv: e.uv_offset || [0, 0]
          };
        });
        model = {
          format_version: "1.12.0",
          "minecraft:geometry": [{
            description: {
              identifier: "geometry.studio." + (parsed.name || "model"),
              texture_width: parsed.resolution?.width || 64,
              texture_height: parsed.resolution?.height || 64
            },
            bones: [{ name: "root", pivot: [0, 0, 0], rotation: [0, 0, 0], cubes }]
          }]
        };
      } else {
        const legacyKey = Object.keys(parsed).find(k => k.startsWith("geometry."));
        if (legacyKey && parsed[legacyKey]) {
          const leg = parsed[legacyKey];
          model = {
            format_version: "1.12.0",
            "minecraft:geometry": [{
              description: {
                identifier: legacyKey,
                texture_width: leg.texturewidth || 64,
                texture_height: leg.textureheight || 64,
                visible_bounds_width: leg.visible_bounds_width || 2,
                visible_bounds_height: leg.visible_bounds_height || 2
              },
              bones: leg.bones || []
            }]
          };
        }
      }
      selectedBoneIdx = 0;
      selectedCubeIdx = 0;
      setStatus("Model synced from project");
      renderInspector();
      draw();
    } catch (e) {
      log("ERROR", "Model parse error: " + e.message);
      setStatus("Parse error: " + e.message);
    }
  };

  window.loadTextureFromHost = function (dataUrl) {
    if (!dataUrl) return;
    const img = new Image();
    img.onload = () => {
      texCanvas.width = img.width || 64;
      texCanvas.height = img.height || 64;
      texCtx.clearRect(0, 0, texCanvas.width, texCanvas.height);
      texCtx.drawImage(img, 0, 0);
      renderUvPreview();
      setStatus("Texture loaded (" + texCanvas.width + "x" + texCanvas.height + ")");
    };
    img.src = dataUrl;
  };

  window.loadAnimationFromHost = function (animJson) {
    try {
      if (!animJson) return;
      const parsed = JSON.parse(animJson);
      if (parsed.animations) {
        animationsDoc = parsed;
        setStatus("Animation synced");
      }
    } catch (e) {
      log("WARN", "Anim parse error: " + e.message);
    }
  };

  // Touch & pointer orbit/pan/pinch gestures
  canvas.addEventListener("pointerdown", e => {
    dragMode = e.button === 2 || e.shiftKey ? "pan" : "orbit";
    lastX = e.clientX;
    lastY = e.clientY;
  });
  canvas.addEventListener("pointermove", e => {
    if (!dragMode) return;
    const dx = e.clientX - lastX, dy = e.clientY - lastY;
    lastX = e.clientX; lastY = e.clientY;
    if (dragMode === "pan") {
      panX += dx * 0.04;
      panY -= dy * 0.04;
    } else {
      yaw += dx * 0.012;
      pitch = Math.max(-1.45, Math.min(1.45, pitch + dy * 0.012));
    }
    draw();
  });
  canvas.addEventListener("pointerup", () => { dragMode = null; });
  canvas.addEventListener("pointercancel", () => { dragMode = null; });
  canvas.addEventListener("wheel", e => {
    e.preventDefault();
    zoom = Math.max(-12, Math.min(30, zoom - e.deltaY * 0.02));
    draw();
  }, { passive: false });

  canvas.addEventListener("touchstart", e => {
    if (e.touches.length === 2) {
      dragMode = null;
      pinchDist = Math.hypot(e.touches[0].clientX - e.touches[1].clientX, e.touches[0].clientY - e.touches[1].clientY);
    }
  }, { passive: true });
  canvas.addEventListener("touchmove", e => {
    if (e.touches.length === 2) {
      const d = Math.hypot(e.touches[0].clientX - e.touches[1].clientX, e.touches[0].clientY - e.touches[1].clientY);
      zoom = Math.max(-12, Math.min(30, zoom + (d - pinchDist) * 0.06));
      pinchDist = d;
      draw();
    }
  }, { passive: true });

  // File input handler for importing local .bbmodel / .png
  const fileInput = document.getElementById("localFileInput");
  if (fileInput) {
    fileInput.addEventListener("change", (ev) => {
      const f = ev.target.files && ev.target.files[0];
      if (!f) return;
      if (f.name.toLowerCase().endsWith(".png")) {
        const reader = new FileReader();
        reader.onload = () => window.loadTextureFromHost(reader.result);
        reader.readAsDataURL(f);
      } else {
        const reader = new FileReader();
        reader.onload = () => window.loadModelFromHost(reader.result);
        reader.readAsText(f);
      }
    });
  }

  window.addEventListener("DOMContentLoaded", () => {
    resize();
    renderInspector();
    log("INFO", "Offline Blockbench Studio initialized cleanly");
    if (bridge) {
      try {
        const initial = bridge.getInitialModelJson && bridge.getInitialModelJson();
        if (initial) window.loadModelFromHost(initial);
        const tex = bridge.getInitialTextureDataUrl && bridge.getInitialTextureDataUrl();
        if (tex) window.loadTextureFromHost(tex);
        const anim = bridge.getInitialAnimationJson && bridge.getInitialAnimationJson();
        if (anim) window.loadAnimationFromHost(anim);
      } catch (e) {
        log("ERROR", "Bridge bootstrap failed: " + e.message);
      }
    }
  });
})();
