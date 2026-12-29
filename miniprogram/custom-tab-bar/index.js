const careMode = require('../utils/care-mode')
const floating = require('../utils/ai-float')

const AI_INDEX = 2

Component({
  observers: {
    hidden(hidden) {
      if (!hidden && !this.data.careHidden) this.measure()
    }
  },
  data: {
    selected: 0,
    hidden: false,
    careHidden: false,
    list: [
      {
        pagePath: '/pages/home/home',
        text: '首页',
        icon: '/assets/tab/home.png',
        activeIcon: '/assets/tab/home-active.png'
      },
      {
        pagePath: '/pages/reminders/reminders',
        text: '提醒',
        icon: '/assets/tab/clock.png',
        activeIcon: '/assets/tab/clock-active.png'
      },
      {
        pagePath: '/pages/ai/ai',
        text: 'AI助手',
        icon: '/assets/tab/chat.png',
        activeIcon: '/assets/tab/chat-active.png'
      },
      {
        pagePath: '/pages/profile/profile',
        text: '我的',
        icon: '/assets/tab/user.png',
        activeIcon: '/assets/tab/user-active.png'
      }
    ]
  },

  /**
   * 自己按当前页面栈同步高亮。
   * 以前只靠各页面 onShow 里的 getTabBar().setData()，一旦组件实例还没挂上
   * （冷启动、按需注入、编译后首次切 tab），高亮就会停在首页不动。
   */
  lifetimes: {
    detached() {
      this.detachedFlag = true
      if (this.offCare) this.offCare()
    },
    attached() {
      this.offCare = careMode.subscribe(() => this.syncCare())
      this.measureVersion = 0
      this.measureKey = ''
      this.lastMeasurement = null
      this.syncCare()
      // attached 时页面栈可能尚未建立，延后一拍再读
      setTimeout(() => {
        if (this.detachedFlag) return
        this.syncSelected()
        this.measure()
      }, 0)
    }
  },

  pageLifetimes: {
    show() {
      this.syncCare()
      // 高亮由当前页 onShow 通过 activate 精确同步；这里不再读页面栈，
      // 避免切页瞬间读到上一页路由而先高亮错项、再闪回本页。
      if (!this.lastMeasurement) this.measure()
    },
    resize() { this.measure(true) }
  },

  methods: {
    syncCare() {
      const careHidden = careMode.current().enabled
      if (careHidden !== this.data.careHidden) {
        this.setData({ careHidden }, () => { if (!careHidden) this.measure(true) })
      }
    },
    // 把 tabBar 顶边的视口坐标写给悬浮组件，球和窗都不会进入这个禁区。
    // 布局未变化时复用上次测量，避免每次切页都查节点并带动悬浮球重排。
    measure(force) {
      if (!this.createSelectorQuery) return
      if (this.data.hidden || this.data.careHidden) return
      const info = wx.getWindowInfo ? wx.getWindowInfo() : wx.getSystemInfoSync()
      const width = info.windowWidth
      const height = info.windowHeight
      const key = width + 'x' + height + ':' + (this.data.selected === AI_INDEX ? 'plain' : 'capsule')
      if (!force && key === this.measureKey) return
      const version = this.measureVersion = (this.measureVersion || 0) + 1
      this.createSelectorQuery().select('.tabbar').boundingClientRect(rect => {
        if (version !== this.measureVersion) return
        const top = rect ? rect.top : 0
        if (!top) return
        const prev = this.lastMeasurement
        this.measureKey = key
        if (prev && prev.width === width && prev.height === height && Math.abs(prev.top - top) < 0.5) return
        this.lastMeasurement = { width, height, top }
        floating.reportBar(this, { width, height, top })
      }).exec()
    },

    syncSelected() {
      const pages = typeof getCurrentPages === 'function' ? getCurrentPages() : []
      if (!pages.length) return
      const route = '/' + pages[pages.length - 1].route
      const index = this.data.list.findIndex((item) => item.pagePath === route)
      if (index >= 0 && index !== this.data.selected) this.activate(index)
      // 注意：不要在这里强制恢复 hidden，修改密码弹层等场景需要主动收起 tabBar
    },

    // 只提交发生变化的字段；值没变时不触发 setData，减少切页时的整栏重绘。
    activate(selected, hidden) {
      const patch = {}
      if (typeof selected === 'number' && selected !== this.data.selected) patch.selected = selected
      if (typeof hidden === 'boolean' && hidden !== this.data.hidden) patch.hidden = hidden
      if (!Object.keys(patch).length) return false
      const styleChanged = patch.selected !== undefined &&
        (patch.selected === AI_INDEX) !== (this.data.selected === AI_INDEX)
      this.setData(patch, () => {
        if (styleChanged && !this.data.hidden && !this.data.careHidden) this.measure(true)
      })
      return true
    },

    onTap(e) {
      const { path } = e.currentTarget.dataset
      const index = Number(e.currentTarget.dataset.index)
      // 乐观更新，避免 switchTab 失败或延迟时高亮不跟着走
      this.activate(index)
      wx.switchTab({ url: path })
    }
  }
})