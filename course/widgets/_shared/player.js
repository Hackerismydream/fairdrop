/*
 * Hello 后端：交互组件的通用步骤控制器。
 *
 * 用法：
 *
 *   const player = HBPlayer.create({
 *     mount: document.querySelector(".controls"), // 控件放进这个元素
 *     total: 12,                                  // 总步数。第 0 步是初始画面，最后一步是 total
 *     render: (step) => { ... },                  // 画出第 step 步的画面。必须能从任意一步直接画出来
 *     interval: 900,                              // 1× 速度下每一步的毫秒数（可选，默认 900）
 *   });
 *
 *   player.setTotal(n);  // 参数变化导致总步数变化时调用。会回到第 0 步
 *   player.reset();      // 回到第 0 步并暂停
 *   player.step();       // 前进一步
 *   player.current();    // 当前是第几步
 *
 * 控件：播放 / 暂停、单步、重置、速度（0.5×、1×、2×）。
 * 如果用户开启了「减少动画」（prefers-reduced-motion: reduce），播放按钮不可用，只能单步。
 * 组件自己的参数控件（滑块、下拉框）可以继续放进同一个 mount 元素。
 */
(function () {
  "use strict";

  // 下拉框的样式。theme.css 只定义了按钮和滑块，这里补上，所有组件保持一致。
  function injectStyle() {
    if (document.getElementById("hb-player-style")) return;
    const style = document.createElement("style");
    style.id = "hb-player-style";
    style.textContent =
      ".controls select { font: inherit; padding: 4px 8px; border-radius: var(--radius-node);" +
      " border: 1px solid var(--border); background: var(--surface); color: var(--text); }" +
      ".controls output { color: var(--text); min-width: 1.5em; }";
    document.head.appendChild(style);
  }

  function create(options) {
    injectStyle();
    const mount = options.mount;
    const render = options.render;
    const baseInterval = options.interval || 900;
    let total = options.total;
    let current = 0;
    let timer = null;
    let speed = 1;

    const reduceQuery = window.matchMedia
      ? window.matchMedia("(prefers-reduced-motion: reduce)")
      : null;

    const playBtn = makeButton("播放", "primary");
    const stepBtn = makeButton("单步");
    const resetBtn = makeButton("重置");

    const speedLabel = document.createElement("label");
    speedLabel.textContent = "速度";
    const speedSelect = document.createElement("select");
    [0.5, 1, 2].forEach(function (s) {
      const opt = document.createElement("option");
      opt.value = String(s);
      opt.textContent = s + "×";
      if (s === 1) opt.selected = true;
      speedSelect.appendChild(opt);
    });
    speedLabel.appendChild(speedSelect);

    mount.appendChild(playBtn);
    mount.appendChild(stepBtn);
    mount.appendChild(resetBtn);
    mount.appendChild(speedLabel);

    function makeButton(text, cls) {
      const b = document.createElement("button");
      b.type = "button";
      b.textContent = text;
      if (cls) b.className = cls;
      return b;
    }

    function reducedMotion() {
      return reduceQuery !== null && reduceQuery.matches;
    }

    function isPlaying() {
      return timer !== null;
    }

    function updateButtons() {
      const atEnd = current >= total;
      playBtn.textContent = isPlaying() ? "暂停" : "播放";
      playBtn.disabled = reducedMotion() || (atEnd && !isPlaying());
      playBtn.title = reducedMotion() ? "系统开启了「减少动画」，请用单步" : "";
      stepBtn.disabled = atEnd;
      speedSelect.disabled = reducedMotion();
    }

    function draw() {
      render(current);
      updateButtons();
    }

    function pause() {
      if (timer !== null) {
        clearInterval(timer);
        timer = null;
      }
      updateButtons();
    }

    function play() {
      if (reducedMotion() || current >= total) return;
      timer = setInterval(function () {
        if (current >= total) {
          pause();
          return;
        }
        current += 1;
        draw();
        if (current >= total) pause();
      }, baseInterval / speed);
      updateButtons();
    }

    function step() {
      pause();
      if (current < total) {
        current += 1;
        draw();
      }
    }

    function reset() {
      pause();
      current = 0;
      draw();
    }

    function setTotal(n) {
      total = n;
      reset();
    }

    playBtn.addEventListener("click", function () {
      if (isPlaying()) pause();
      else play();
    });
    stepBtn.addEventListener("click", step);
    resetBtn.addEventListener("click", reset);
    speedSelect.addEventListener("change", function () {
      speed = Number(speedSelect.value);
      if (isPlaying()) {
        pause();
        play();
      }
    });

    if (reduceQuery !== null) {
      const onChange = function () {
        if (reducedMotion()) pause();
        updateButtons();
      };
      if (reduceQuery.addEventListener) reduceQuery.addEventListener("change", onChange);
      else if (reduceQuery.addListener) reduceQuery.addListener(onChange);
    }

    draw();

    return {
      step: step,
      reset: reset,
      setTotal: setTotal,
      redraw: draw,
      current: function () {
        return current;
      },
    };
  }

  window.HBPlayer = { create: create };
})();
