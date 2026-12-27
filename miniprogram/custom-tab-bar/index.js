const floating = require('../utils/ai-float')

Component({
  observers: {
    hidden() { if (this.measure) this.measure() }
  },
  data: {
    selected: 0,
    hidden: false,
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
    attached() {
      // attached 时页面栈可能尚未建立，延后一拍再读
      setTimeout(() => { this.syncSelected(); this.measure() }, 0)
    }
  },

  pageLifetimes: {
    show() {
      this.syncSelected()
      this.measure()
    },
    resize() { this.measure() }
  },

  methods: {
    // 把 tabBar 顶边的视口坐标写给悬浮组件，球和窗都不会进入这个禁区。
    measure() {
      if (!this.createSelectorQuery) return
      const info = wx.getWindowInfo ? wx.getWindowInfo() : wx.getSystemInfoSync()
      const size = { width: info.windowWidth, height: info.windowHeight }
      const version = this.measureVersion = {}
      this.createSelectorQuery().select('.tabbar').boundingClientRect(rect => {
        if (version === this.measureVersion) floating.reportBar(this, { ...size, top: rect && rect.top })
      }).exec()
    },

    syncSelected() {
      const pages = typeof getCurrentPages === 'function' ? getCurrentPages() : []
      if (!pages.length) return
      const route = '/' + pages[pages.length - 1].route
      const index = this.data.list.findIndex((item) => item.pagePath === route)
      if (index >= 0 && index !== this.data.selected) {
        this.setData({ selected: index })
      }
      // 注意：不要在这里强制恢复 hidden，修改密码弹层等场景需要主动收起 tabBar
    },

    onTap(e) {
      const { index, path } = e.currentTarget.dataset
      // 乐观更新，避免 switchTab 失败或延迟时高亮不跟着走
      if (index !== this.data.selected) this.setData({ selected: index })
      wx.switchTab({ url: path })
    }
  }
})
