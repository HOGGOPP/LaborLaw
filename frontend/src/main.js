import { createApp } from 'vue'
import {
  ElAlert,
  ElEmpty,
  ElSkeleton,
  ElTabs,
  ElTabPane,
  ElButton,
  ElConfigProvider,
  ElCard,
  ElDescriptions,
  ElDescriptionsItem,
  ElDialog,
  ElForm,
  ElFormItem,
  ElIcon,
  ElInput,
  ElInputNumber,
  ElLoading,
  ElOption,
  ElPagination,
  ElSelect,
  ElTable,
  ElTableColumn,
  ElTag
} from 'element-plus'
import 'element-plus/dist/index.css'
import './styles/tokens.css'
import './styles.css'
import './styles/consult.css'
import './styles/answers.css'
import './styles/knowledge.css'
import App from './App.vue'

const app = createApp(App)

const components = {
  ElAlert,
  ElEmpty,
  ElSkeleton,
  ElTabs,
  ElTabPane,
  ElButton,
  ElConfigProvider,
  ElCard,
  ElDescriptions,
  ElDescriptionsItem,
  ElDialog,
  ElForm,
  ElFormItem,
  ElIcon,
  ElInput,
  ElInputNumber,
  ElOption,
  ElPagination,
  ElSelect,
  ElTable,
  ElTableColumn,
  ElTag
}

Object.entries(components).forEach(([name, component]) => {
  app.component(name, component)
})

app.directive('loading', ElLoading)
app.mount('#app')
