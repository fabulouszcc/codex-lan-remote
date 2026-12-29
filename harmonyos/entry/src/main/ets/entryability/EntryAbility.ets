import { UIAbility } from '@kit.AbilityKit'
import { window } from '@kit.ArkUI'

export default class EntryAbility extends UIAbility {
  onWindowStageCreate(stage: window.WindowStage): void {
    stage.loadContent('pages/Index')
  }

  onForeground(): void {
    AppStorage.setOrCreate('lanForeground', true)
  }

  onBackground(): void {
    AppStorage.setOrCreate('lanForeground', false)
  }
}
